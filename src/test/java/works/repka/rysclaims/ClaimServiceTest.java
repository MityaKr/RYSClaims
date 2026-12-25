package works.repka.rysclaims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import works.repka.rysclaims.data.Chunks;
import works.repka.rysclaims.data.ClaimData;
import works.repka.rysclaims.data.Rights;
import works.repka.rysclaims.data.Settings;
import works.repka.rysclaims.data.TeamLand;
import works.repka.rysclaims.server.ClaimService;
import works.repka.rysclaims.server.ClaimService.Skip;

/** Сервис земли без игры: занять, лимиты, освобождение с отсчётом, прогрузка, права, события команд. */
class ClaimServiceTest {
    static final String OW = "minecraft:overworld";
    static final UUID TEAM = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000bb");
    static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID MEMBER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final UUID GUEST = UUID.fromString("00000000-0000-0000-0000-000000000003");
    static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-000000000004");
    static final UUID ALLY = UUID.fromString("00000000-0000-0000-0000-000000000005");

    Settings settings;
    FakeTeams teams;
    ClaimData data;
    long now;
    final List<String> events = new ArrayList<>();
    ClaimService service;

    @BeforeEach
    void setUp() {
        settings = new Settings();
        teams = new FakeTeams().team(TEAM, LEADER, MEMBER).join(TEAM, GUEST, "guest").team(OTHER, ALLY)
            .perm(ClaimService.PERM_CLAIM, "leader", "officer", "member").perm(ClaimService.PERM_RIGHTS, "leader");
        data = new ClaimData(settings.defaultRights);
        now = 1_000_000L;
        service = new ClaimService(data, () -> settings, teams, () -> now, new ClaimService.Hooks() {
            @Override
            public void claimed(UUID team, String dimension, LongList chunks) {
                events.add("claimed " + chunks.size());
            }

            @Override
            public void released(UUID team, String dimension, LongList chunks) {
                events.add("released " + chunks.size());
            }

            @Override
            public void accessChanged() {
                events.add("access");
            }
        });
    }

    /** З6: каждая правка, от которой зависит доступ, поднимает версию прав (рассылка клиентам). */
    @Test
    void accessEditsRaiseVersion() {
        service.trust(TEAM, STRANGER, true);
        assertEquals(Rights.Relation.ALLY, service.relation(STRANGER, TEAM));
        assertFalse(service.trust(TEAM, STRANGER, true), "повтор ничего не меняет");
        service.setFlag(TEAM, TeamLand.Flag.PVP, false);
        service.applyPreset(TEAM, Rights.Preset.OPEN);
        service.toggleRight(TEAM, Rights.Action.BUILD, Rights.Column.ALL, false);
        service.toggleBypass(STRANGER);
        assertEquals(List.of("access", "access", "access", "access", "access"), events);
        assertTrue(service.allows(STRANGER, OTHER, Rights.Action.BUILD), "оператор");
    }

    static LongList one(int x, int z) {
        return LongArrayList.of(Chunks.pack(x, z));
    }

    @Test
    void claimSquareAndOrderFromCenter() {
        LongList sq = Chunks.square(5, 5, 1);
        assertEquals(9, sq.size());
        assertEquals(Chunks.pack(5, 5), sq.getLong(0));
        ClaimService.Result r = service.claim(LEADER, TEAM, OW, sq, false);
        assertEquals(9, r.done);
        assertEquals(9, data.claimed(TEAM));
        assertEquals(TEAM, data.owner(OW, Chunks.pack(4, 6)));
        assertEquals(List.of("claimed 9"), events);
        // повтор: уже свои
        assertEquals(9, service.claim(LEADER, TEAM, OW, sq, false).skipped.get(Skip.ALREADY));
        // радиус 15 укладывается в потолок правки
        assertEquals(961, Chunks.square(0, 0, 15).size());
        assertEquals(961, new it.unimi.dsi.fastutil.longs.LongOpenHashSet(Chunks.square(0, 0, 15)).size());
    }

    @Test
    void limitClaimsNearestFirst() {
        settings.claimsPerTeam = 5;
        ClaimService.Result r = service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        assertEquals(5, r.done);
        assertEquals(4, r.skipped.get(Skip.LIMIT));
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)));
        // личная добавка участника в режиме «наибольшая» открывает лимит
        service.addPlayerBonus(MEMBER, 3, 0);
        assertEquals(8, service.limits(TEAM).claims);
        assertEquals(3, service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false).done);
        // оператор идёт мимо лимита
        assertEquals(25 - 8, service.claim(null, TEAM, OW, Chunks.square(0, 0, 2), true).done);
        assertEquals(25, data.claimed(TEAM));
    }

    @Test
    void otherTeamRightsAndDimension() {
        service.claim(ALLY, OTHER, OW, one(1, 1), false);
        ClaimService.Result r = service.claim(LEADER, TEAM, OW, Chunks.square(1, 1, 0), false);
        assertEquals(1, r.skipped.get(Skip.OTHER_TEAM));
        // гость без права занимать
        assertEquals(1, service.claim(GUEST, TEAM, OW, one(9, 9), false).skipped.get(Skip.NO_RIGHT));
        // игрок не из этой команды не может занять ей землю
        assertEquals(1, service.claim(STRANGER, TEAM, OW, one(9, 9), false).skipped.get(Skip.NO_RIGHT));
        // измерения без привата, в том числе по маске мода
        assertEquals(1, service.claim(LEADER, TEAM, "ae2:spatial_storage", one(0, 0), false).skipped.get(Skip.DIMENSION));
        settings.disabledDimensions.add("twilight:*");
        assertEquals(1, service.claim(LEADER, TEAM, "twilight:forest", one(0, 0), false).skipped.get(Skip.DIMENSION));
        settings.onlyDimensions.add(OW);
        assertEquals(1, service.claim(LEADER, TEAM, "minecraft:the_nether", one(0, 0), false).skipped.get(Skip.DIMENSION));
        assertEquals(1, service.claim(LEADER, TEAM, OW, one(0, 0), false).done);
    }

    @Test
    void releaseCountdownKeepAndTick() {
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        service.load(LEADER, TEAM, OW, one(0, 0), true, false);
        events.clear();
        ClaimService.Result r = service.release(MEMBER, TEAM, OW, Chunks.square(0, 0, 1), false);
        assertEquals(9, r.done);
        // отсчёт идёт: земля, прогрузка и лимит держатся, чужой занять не может
        assertEquals(9, data.claimed(TEAM));
        assertEquals(1, data.forced(TEAM));
        assertEquals(1, service.claim(ALLY, OTHER, OW, one(1, 1), false).skipped.get(Skip.OTHER_TEAM));
        assertFalse(service.can(STRANGER, OW, Chunks.pack(0, 0), Rights.Action.BUILD));
        // на освобождаемом чанке прогрузку не включить
        assertEquals(1, service.load(LEADER, TEAM, OW, one(1, 0), true, false).skipped.get(Skip.RELEASING));
        now += 10_000;
        service.tick();
        assertEquals(9, data.claimed(TEAM));
        // «Оставить» отменяет всё
        assertEquals(9, service.keep(LEADER, TEAM, false));
        now += 60_000;
        service.tick();
        assertEquals(9, data.claimed(TEAM));
        // снова освобождаем и ждём конца
        service.release(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        now += 29_999;
        service.tick();
        assertEquals(9, data.claimed(TEAM));
        now += 1;
        service.tick();
        assertEquals(0, data.claimed(TEAM));
        assertEquals(0, data.forced(TEAM));
        assertNull(data.owner(OW, Chunks.pack(0, 0)));
        assertEquals(List.of("released 9"), events);
        // гость не освобождает
        service.claim(LEADER, TEAM, OW, one(3, 3), false);
        assertEquals(1, service.release(GUEST, TEAM, OW, one(3, 3), false).skipped.get(Skip.NO_RIGHT));
        assertEquals(-1, service.keep(GUEST, TEAM, false));
    }

    @Test
    void releaseNowWhenNoCountdownAndReclaimKeeps() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        service.release(LEADER, TEAM, OW, one(0, 0), false);
        // занять свой освобождаемый чанк значит оставить его
        assertEquals(1, service.claim(LEADER, TEAM, OW, one(0, 0), false).done);
        assertFalse(data.get(OW, Chunks.pack(0, 0)).releasing());
        settings.releaseSeconds = 0;
        service.release(LEADER, TEAM, OW, one(0, 0), false);
        assertEquals(0, data.claimed(TEAM));
    }

    /** Ядро 1.24, {@code ClaimsApi}: мод занимает как оператор (без лимита и соседства) и освобождает сразу, без отсчёта. */
    @Test
    void modClaimsAndReleasesNow() {
        settings.adjacentOnly = true;
        ClaimService.Result r = service.claim(null, ClaimService.SERVER_LAND, OW, one(50, 50), true);
        assertEquals(1, r.done);
        assertEquals(1, service.claim(null, ClaimService.SERVER_LAND, OW, one(60, 60), true).done, "соседство мода не держит");
        assertEquals(1, service.claim(null, ClaimService.SERVER_LAND, OW, one(50, 50), true).skipped.get(Skip.ALREADY));
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        assertEquals(1, service.claim(null, ClaimService.SERVER_LAND, OW, one(0, 0), true).skipped.get(Skip.OTHER_TEAM), "чужое не берёт");
        assertEquals(1, service.load(null, ClaimService.SERVER_LAND, OW, one(50, 50), true, true).done);
        // свой освобождаемый чанк уходит сразу, отсчёт сбрасывается
        service.release(null, ClaimService.SERVER_LAND, OW, one(60, 60), true);
        events.clear();
        LongList both = new LongArrayList(new long[] {Chunks.pack(50, 50), Chunks.pack(60, 60), Chunks.pack(0, 0), Chunks.pack(7, 7)});
        ClaimService.Result gone = service.releaseNow(ClaimService.SERVER_LAND, OW, both);
        assertEquals(2, gone.done);
        assertEquals(1, gone.skipped.get(Skip.NOT_OWNER));
        assertEquals(1, gone.skipped.get(Skip.NOT_CLAIMED));
        assertEquals(0, data.claimed(ClaimService.SERVER_LAND));
        assertEquals(0, data.forced(ClaimService.SERVER_LAND));
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)));
        assertEquals(List.of("released 2"), events);
        assertTrue(service.releasing(ClaimService.SERVER_LAND)[0] == 0, "отсчёт не остался");
        now += 60_000;
        service.tick();
        assertEquals(List.of("released 2"), events, "отсчёт не освобождает второй раз");
    }

    @Test
    void releaseSurvivesReload() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        service.release(LEADER, TEAM, OW, one(0, 0), false);
        ClaimData loaded = ClaimData.load(data.save(), settings.defaultRights);
        ClaimService again = new ClaimService(loaded, () -> settings, teams, () -> now + 31_000, new ClaimService.Hooks() {});
        again.tick();
        assertEquals(0, loaded.claimed(TEAM));
    }

    @Test
    void forceLimitAndOwnership() {
        settings.forcePerTeam = 2;
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        ClaimService.Result r = service.load(MEMBER, TEAM, OW, Chunks.square(0, 0, 1), true, false);
        assertEquals(2, r.done);
        assertEquals(7, r.skipped.get(Skip.FORCE_LIMIT));
        assertEquals(1, service.load(LEADER, TEAM, OW, one(50, 50), true, false).skipped.get(Skip.NOT_CLAIMED));
        service.claim(ALLY, OTHER, OW, one(50, 50), false);
        assertEquals(1, service.load(LEADER, TEAM, OW, one(50, 50), true, false).skipped.get(Skip.NOT_OWNER));
        assertEquals(2, service.load(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false, false).done);
        assertEquals(0, data.forced(TEAM));
        // личная добавка прогрузки
        service.addPlayerBonus(LEADER, 0, 5);
        assertEquals(7, service.limits(TEAM).force);
        assertEquals(7, service.load(LEADER, TEAM, OW, Chunks.square(0, 0, 1), true, false).done);
    }

    @Test
    void adjacentOnly() {
        settings.adjacentOnly = true;
        assertEquals(1, service.claim(LEADER, TEAM, OW, one(0, 0), false).done);
        assertEquals(1, service.claim(LEADER, TEAM, OW, one(5, 5), false).skipped.get(Skip.NOT_ADJACENT));
        // цепочка в одном выделении растёт от своей земли, даже если идёт не по порядку
        LongList chain = LongArrayList.of(Chunks.pack(3, 0), Chunks.pack(2, 0), Chunks.pack(1, 0));
        assertEquals(3, service.claim(LEADER, TEAM, OW, chain, false).done);
        // касание углом не считается
        assertEquals(1, service.claim(LEADER, TEAM, OW, one(4, 1), false).skipped.get(Skip.NOT_ADJACENT));
    }

    @Test
    void accessByRelation() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        long c = Chunks.pack(0, 0);
        // по умолчанию: строить команда, открывать и двери команда и союз
        assertTrue(service.can(LEADER, OW, c, Rights.Action.BUILD));
        assertTrue(service.can(MEMBER, OW, c, Rights.Action.BUILD));
        assertFalse(service.can(GUEST, OW, c, Rights.Action.BUILD));
        assertTrue(service.can(GUEST, OW, c, Rights.Action.OPEN)); // гость получает столбец «Союзники»
        assertFalse(service.can(STRANGER, OW, c, Rights.Action.OPEN));
        assertFalse(service.can(ALLY, OW, c, Rights.Action.OPEN));
        teams.ally(TEAM, OTHER);
        assertTrue(service.can(ALLY, OW, c, Rights.Action.OPEN));
        assertFalse(service.can(ALLY, OW, c, Rights.Action.BUILD));
        // доверенный игрок это столбец «Союзники»
        data.landOrCreate(TEAM).trusted.add(STRANGER);
        assertTrue(service.can(STRANGER, OW, c, Rights.Action.USE));
        // настройка сервера «Союзники: никто»
        settings.allyMode = Settings.AllyMode.NONE;
        assertFalse(service.can(STRANGER, OW, c, Rights.Action.USE));
        assertFalse(service.can(ALLY, OW, c, Rights.Action.USE));
        settings.allyMode = Settings.AllyMode.ALL;
        UUID random = UUID.randomUUID();
        assertTrue(service.can(random, OW, c, Rights.Action.USE));
        settings.allyMode = Settings.AllyMode.TEAM;
        // открытая база
        data.landOrCreate(TEAM).rights.apply(Rights.Preset.OPEN);
        assertTrue(service.can(random, OW, c, Rights.Action.BUILD));
        // режим оператора и выключенная защита
        data.landOrCreate(TEAM).rights.apply(Rights.Preset.TEAM);
        assertFalse(service.can(random, OW, c, Rights.Action.BUILD));
        assertTrue(service.toggleBypass(random));
        assertTrue(service.can(random, OW, c, Rights.Action.BUILD));
        assertFalse(service.toggleBypass(random));
        settings.protection = false;
        assertTrue(service.can(random, OW, c, Rights.Action.BUILD));
    }

    @Test
    void wilderness() {
        long free = Chunks.pack(100, 100);
        assertTrue(service.can(STRANGER, OW, free, Rights.Action.BUILD));
        settings.noWilderness = true;
        assertFalse(service.can(STRANGER, OW, free, Rights.Action.BUILD));
        settings.noWildernessDimensions.add("minecraft:the_nether");
        assertTrue(service.can(STRANGER, OW, free, Rights.Action.BUILD)); // список главнее общего флага
        assertFalse(service.can(STRANGER, "minecraft:the_nether", free, Rights.Action.BUILD));
    }

    @Test
    void machines() {
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 3), false);
        long target = Chunks.pack(0, 0);
        // профиль участника действует с его правами
        assertTrue(service.canMachine(OW, Long.MIN_VALUE, MEMBER, target, Rights.Action.BUILD));
        // общий профиль без места: «Машины снаружи» выключены
        assertFalse(service.canMachine(OW, Long.MIN_VALUE, STRANGER, target, Rights.Action.BUILD));
        assertFalse(service.canMachine(OW, Long.MIN_VALUE, null, target, Rights.Action.BUILD));
        // машина на своей земле в двух чанках от цели работает, в трёх нет
        assertTrue(service.canMachine(OW, Chunks.pack(2, 2), null, target, Rights.Action.BUILD));
        assertFalse(service.canMachine(OW, Chunks.pack(3, 0), null, target, Rights.Action.BUILD));
        // машина с чужой земли через границу не работает
        service.claim(ALLY, OTHER, OW, one(4, 0), false);
        assertFalse(service.canMachine(OW, Chunks.pack(4, 0), null, Chunks.pack(3, 0), Rights.Action.BUILD));
        // переключатели команды
        TeamLand land = data.land(TEAM);
        land.flag(TeamLand.Flag.MACHINES_INSIDE, false);
        assertFalse(service.canMachine(OW, Chunks.pack(1, 1), null, target, Rights.Action.BUILD));
        land.flag(TeamLand.Flag.MACHINES_OUTSIDE, true);
        assertTrue(service.canMachine(OW, Long.MIN_VALUE, null, target, Rights.Action.BUILD));
        land.flag(TeamLand.Flag.MACHINES_OUTSIDE, false);
        land.flag(TeamLand.Flag.MACHINES_PROFILE, false);
        assertFalse(service.canMachine(OW, Long.MIN_VALUE, MEMBER, target, Rights.Action.BUILD));
        // на свободной земле машине можно
        assertTrue(service.canMachine(OW, Long.MIN_VALUE, null, Chunks.pack(90, 90), Rights.Action.BUILD));
    }

    @Test
    void joinMovesPersonalLandIfLimitAllows() {
        UUID newbie = UUID.fromString("00000000-0000-0000-0000-000000000009");
        service.claim(newbie, newbie, OW, Chunks.square(20, 20, 1), false);
        assertEquals(9, data.claimed(newbie));
        settings.claimsPerTeam = 12;
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false); // 9 из 12
        teams.join(TEAM, newbie, "member");
        assertFalse(service.joined(TEAM, newbie)); // 9 + 9 > 12: земля остаётся личной
        assertEquals(9, data.claimed(newbie));
        settings.claimsPerTeam = 18;
        assertTrue(service.joined(TEAM, newbie));
        assertEquals(18, data.claimed(TEAM));
        assertEquals(0, data.claimed(newbie));
        assertEquals(TEAM, data.owner(OW, Chunks.pack(20, 20)));
    }

    @Test
    void mergeAndUndo() {
        service.claim(ALLY, OTHER, OW, Chunks.square(10, 10, 1), false);
        service.load(ALLY, OTHER, OW, one(10, 10), true, false);
        service.addBonus(OTHER, 7, 1);
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        service.merged(OTHER, TEAM);
        assertEquals(10, data.claimed(TEAM));
        assertEquals(1, data.forced(TEAM));
        assertEquals(7, data.land(TEAM).bonusClaims);
        assertEquals(0, data.claimed(OTHER));
        service.mergeUndone(OTHER, TEAM);
        assertEquals(1, data.claimed(TEAM));
        assertEquals(9, data.claimed(OTHER));
        assertEquals(1, data.forced(OTHER));
        assertEquals(7, data.land(OTHER).bonusClaims);
        assertEquals(0, data.land(TEAM).bonusClaims);
    }

    /** Отмена слияния: чанк, занятый третьей командой, остаётся у неё; участки обеих команд с прежними номерами и именами. */
    @Test
    void mergeUndoKeepsPlotsAndThirdTeam() {
        settings.releaseSeconds = 0;
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false); // 9, участок команды
        service.claim(ALLY, OTHER, OW, Chunks.square(3, 0, 1), false); // 9, касается стороной (x 2 и 3)
        int teamPlot = data.get(OW, Chunks.pack(0, 0)).plot(), otherPlot = data.get(OW, Chunks.pack(3, 0)).plot();
        service.renamePlot(LEADER, TEAM, teamPlot, "Дом", false);
        service.renamePlot(ALLY, OTHER, otherPlot, "Ферма", false);
        service.merged(OTHER, TEAM);
        // принимающая освобождает чанк влившейся, его занимает третья команда
        UUID third = UUID.fromString("00000000-0000-0000-0000-0000000000a3");
        service.release(LEADER, TEAM, OW, one(4, 1), false);
        service.tick();
        service.claim(null, third, OW, one(4, 1), true);
        service.mergeUndone(OTHER, TEAM);
        assertEquals(third, data.owner(OW, Chunks.pack(4, 1)), "чанк третьей команды не отнят");
        assertEquals(OTHER, data.owner(OW, Chunks.pack(3, 0)));
        assertEquals("Дом", service.plot(TEAM, data.get(OW, Chunks.pack(0, 0)).plot()).name, "имя участка принимающей на месте");
        assertEquals("Ферма", service.plot(OTHER, data.get(OW, Chunks.pack(3, 0)).plot()).name, "имя участка влившейся вернулось");
        assertEquals(teamPlot, data.get(OW, Chunks.pack(0, 0)).plot(), "номер участка принимающей прежний");
    }

    @Test
    void rightsEditing() {
        assertTrue(service.editsRights(LEADER, TEAM, false));
        assertFalse(service.editsRights(MEMBER, TEAM, false));
        assertFalse(service.editsRights(STRANGER, TEAM, false));
        settings.teamsEditRights = false;
        assertFalse(service.editsRights(LEADER, TEAM, false));
        assertTrue(service.editsRights(null, TEAM, true));
    }

    /** Возврат команды из архива снимает отсчёт распада (перепроверка 18.11, пункт 2), своё освобождение остаётся. */
    @Test
    void restoredTeamKeepsLand() {
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        service.release(LEADER, TEAM, OW, one(1, 1), false);
        assertTrue(data.get(OW, Chunks.pack(1, 1)).releasing(), "своё освобождение до распада");
        service.disbanded(TEAM, "Team");
        assertTrue(data.get(OW, Chunks.pack(0, 0)).releasing());
        now += 1000;
        assertEquals(8, service.restored(TEAM));
        assertFalse(data.get(OW, Chunks.pack(0, 0)).releasing(), "отсчёт распада снят");
        assertTrue(data.archive().isEmpty(), "запись архива ушла");
        assertEquals(0, service.restored(TEAM), "второй раз ничего");
        now += ClaimService.WEEK_MS;
        service.tick();
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)), "через неделю земля на месте");
    }

    /** З11: вопрос о личной земле, «Оставить себе», «Забрать свои чанки» по полю by, распад на 7 дней, лишнее после слияния. */
    @Test
    void membershipRules() {
        UUID newbie = UUID.fromString("00000000-0000-0000-0000-000000000009");
        service.claim(newbie, newbie, OW, Chunks.square(20, 20, 1), false);
        teams.join(TEAM, newbie, "member");
        assertTrue(service.personalPending(newbie));
        service.keepPersonal(newbie);
        assertFalse(service.personalPending(newbie), "ответ «Оставить» больше не спрашивается");
        assertTrue(ClaimData.load(data.save(), settings.defaultRights).bonus(newbie).keepPersonal, "ответ переживает перезапуск");
        assertTrue(service.joined(TEAM, newbie), "передумал: «Отдать» через команду");
        assertFalse(service.personalPending(newbie));

        // принесённое из личной земли помечено; занятое для команды остаётся команде (перепроверка 18.11, пункт 1)
        service.claim(newbie, TEAM, OW, one(40, 40), false);
        assertEquals(9, service.broughtBy(TEAM, newbie).get(OW).size(), "только отданная личная земля");
        assertTrue(ClaimData.load(data.save(), settings.defaultRights).get(OW, Chunks.pack(20, 20)).brought(), "пометка переживает перезапуск");
        teams.leave(newbie);
        assertEquals(9, service.takeBack(newbie, TEAM));
        assertEquals(newbie, data.owner(OW, Chunks.pack(20, 20)));
        assertFalse(data.get(OW, Chunks.pack(20, 20)).brought(), "вернувшийся чанк снова личный");
        assertEquals(TEAM, data.owner(OW, Chunks.pack(40, 40)), "занятое для команды не забрать");

        // распад: отсчёт 7 дней, защита держится
        service.claim(LEADER, TEAM, OW, one(60, 60), false);
        service.disbanded(TEAM, "Team");
        assertTrue(data.get(OW, Chunks.pack(60, 60)).releasing());
        now += ClaimService.WEEK_MS - 1000;
        service.tick();
        assertEquals(TEAM, data.owner(OW, Chunks.pack(60, 60)), "через 6 дней земля ещё держится");
        assertEquals(1, data.archive().size());
        now += 2000;
        service.tick();
        assertNull(data.owner(OW, Chunks.pack(60, 60)));
    }

    @Test
    void overLimitAfterMergeStaysAWeek() {
        settings.claimsPerTeam = 10;
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false); // 9
        service.claim(ALLY, OTHER, OW, Chunks.square(10, 10, 1), false); // 9
        assertEquals(8, service.mergePreview(OTHER, TEAM)[1]);
        service.merged(OTHER, TEAM);
        service.overLimitTick();
        assertTrue(data.land(TEAM).overSince > 0);
        assertEquals(0, service.claim(LEADER, TEAM, OW, one(30, 30), false).done, "сверх лимита занимать нельзя");
        now += ClaimService.WEEK_MS + 1;
        service.overLimitTick();
        assertEquals(8, service.releasing(TEAM)[0], "через неделю лишнее освобождается с отсчётом");
    }

    /** Простой команды: прогрузка снимается, за неделю предупреждение, потом земля освобождается; вход сбрасывает. */
    @Test
    void idleTeamLosesLand() {
        long day = 24L * 3600 * 1000;
        settings.idleUnforceDays = 10;
        settings.idleUnclaimDays = 30;
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        service.load(LEADER, TEAM, OW, one(0, 0), true, false);
        service.idleTick(); // первый проход: отсчёт с сейчас
        assertTrue(data.land(TEAM).lastSeen > 0);
        now += 11 * day;
        service.idleTick();
        assertEquals(0, data.forced(TEAM), "через 10 дней прогрузка снята");
        assertFalse(data.land(TEAM).idleWarned);
        now += 13 * day; // 24-й день: за неделю до снятия
        service.idleTick();
        assertTrue(data.land(TEAM).idleWarned, "предупреждение за неделю");
        assertEquals(0, service.releasing(TEAM)[0]);
        service.seen(TEAM);
        assertFalse(data.land(TEAM).idleWarned, "вход сбрасывает");
        now += 31 * day;
        service.idleTick();
        assertEquals(9, service.releasing(TEAM)[0], "через 30 дней без входа земля освобождается");
        settings.idleUnclaimDays = 0;
    }

    /** Личная земля участника команды: простой снимает его собственный вход, вход одной только команды её не трогает. */
    @Test
    void personalLandOfMemberKeepsByOwnLogin() {
        long day = 24L * 3600 * 1000;
        settings.idleUnclaimDays = 30;
        UUID newbie = UUID.fromString("00000000-0000-0000-0000-000000000009");
        service.claim(newbie, newbie, OW, Chunks.square(20, 20, 1), false);
        teams.join(TEAM, newbie, "member");
        service.idleTick();
        now += 24 * day;
        service.idleTick();
        assertTrue(data.land(newbie).idleWarned);
        service.seen(newbie);
        assertFalse(data.land(newbie).idleWarned, "свой вход сохраняет личную землю");
        now += 24 * day;
        service.idleTick();
        assertEquals(0, service.releasing(newbie)[0]);
        settings.idleUnclaimDays = 0;
    }

    /** Вопрос о личной земле: без ответа раз в сутки, «Оставить себе» навсегда, старое «спрошен» спрашивается ещё раз. */
    @Test
    void personalQuestionRepeatsDaily() {
        UUID newbie = UUID.fromString("00000000-0000-0000-0000-000000000009");
        service.claim(newbie, newbie, OW, Chunks.square(20, 20, 1), false);
        assertFalse(service.askPersonal(newbie), "без команды спрашивать не о чем");
        teams.join(TEAM, newbie, "member");
        assertTrue(service.askPersonal(newbie));
        service.askedPersonal(newbie);
        assertFalse(service.askPersonal(newbie));
        now += ClaimService.ASK_MS - 1;
        assertFalse(service.askPersonal(newbie), "сутки ещё не прошли");
        ClaimData saved = ClaimData.load(data.save(), settings.defaultRights);
        assertEquals(data.bonus(newbie).askedAt, saved.bonus(newbie).askedAt, "время вопроса переживает перезапуск");
        now += 1;
        assertTrue(service.askPersonal(newbie), "через сутки снова");
        var old = data.save();
        old.getCompound("players").getCompound(newbie.toString()).remove("askedAt");
        assertEquals(0, ClaimData.load(old, settings.defaultRights).bonus(newbie).askedAt, "мир до 0.2.18: спросить ещё раз");
        service.keepPersonal(newbie);
        now += 10 * ClaimService.ASK_MS;
        assertFalse(service.askPersonal(newbie), "«Оставить себе» запоминается");
        settings.claimsPerTeam = 8;
        assertFalse(service.personalFits(TEAM, newbie));
        assertFalse(service.joined(TEAM, newbie));
        settings.claimsPerTeam = 500;
        assertTrue(service.joined(TEAM, newbie), "отдать можно и после отказа");
    }

    /** Что открывает союз: то же, что союзнику разрешено на деле, с правами участков и настройкой сервера. */
    @Test
    void allyBitsMatchWhatAllyCanDo() {
        teams.ally(TEAM, OTHER);
        for (Rights.Preset p : Rights.Preset.values()) {
            service.applyPreset(TEAM, p);
            for (Settings.AllyMode m : List.of(Settings.AllyMode.TEAM, Settings.AllyMode.NONE)) {
                settings.allyMode = m;
                assertEquals(service.accessBits(ALLY, TEAM), service.allyBits(TEAM), p + " " + m);
            }
        }
        settings.allyMode = Settings.AllyMode.TEAM;
        service.applyPreset(TEAM, Rights.Preset.TEAM);
        int build = 1 << Rights.Action.BUILD.ordinal(), open = 1 << Rights.Action.OPEN.ordinal();
        assertEquals(0, service.allyBits(TEAM) & build);
        service.claim(LEADER, TEAM, OW, one(5, 5), false);
        service.setPlotRights(LEADER, TEAM, data.get(OW, Chunks.pack(5, 5)).plot(), Rights.openBase(), false);
        assertTrue((service.allyBits(TEAM) & open) != 0, "открытый участок виден");
        UUID fresh = UUID.randomUUID();
        teams.team(fresh, STRANGER).ally(fresh, OTHER);
        assertEquals(service.accessBits(ALLY, fresh), service.allyBits(fresh), "земли ещё нет: права по умолчанию");
        settings.protection = false;
        assertEquals(15, service.allyBits(TEAM), "защита выключена: открыто всё");
        settings.protection = true;
    }

    /** Биты доступа одним расчётом совпадают с allows по каждому действию. */
    @Test
    void accessBitsMatchAllows() {
        service.trust(TEAM, STRANGER, true);
        for (UUID who : List.of(LEADER, MEMBER, GUEST, STRANGER, ALLY)) {
            int bits = 0;
            for (Rights.Action a : Rights.Action.values()) if (service.allows(who, TEAM, a)) bits |= 1 << a.ordinal();
            assertEquals(bits, service.accessBits(who, TEAM), who.toString());
        }
    }

    /** Земля сервера: занимает оператор без лимита, чужие и любая команда не строят, простой её не снимает. */
    @Test
    void serverLand() {
        TeamLand land = data.landOrCreate(ClaimService.SERVER_LAND);
        land.legacyName = "Сервер";
        land.legacySource = "server";
        settings.claimsPerTeam = 1;
        assertEquals(9, service.claim(null, ClaimService.SERVER_LAND, OW, Chunks.square(50, 50, 1), true).done, "оператор без лимита");
        assertFalse(service.can(LEADER, OW, Chunks.pack(50, 50), Rights.Action.BUILD));
        assertFalse(service.can(STRANGER, OW, Chunks.pack(50, 50), Rights.Action.OPEN));
        assertEquals(0, service.claim(LEADER, ClaimService.SERVER_LAND, OW, one(60, 60), false).done, "игрок не занимает для сервера");
        settings.idleUnclaimDays = 1;
        now += 10L * 86_400_000L;
        service.idleTick();
        service.idleTick();
        assertEquals(0, service.releasing(ClaimService.SERVER_LAND)[0], "простой не снимает");
        settings.idleUnclaimDays = 0;
        settings.claimsPerTeam = 500;
    }

    /** Свои права участка: открытый участок у закрытой команды, разрез сохраняет права, файл тоже. */
    @Test
    void plotOwnRights() {
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        service.claim(LEADER, TEAM, OW, one(5, 5), false);
        int shop = data.get(OW, Chunks.pack(5, 5)).plot();
        assertFalse(service.can(STRANGER, OW, Chunks.pack(5, 5), Rights.Action.OPEN));
        assertFalse(service.setPlotRights(MEMBER, TEAM, shop, Rights.openBase(), false), "участнику без права нельзя");
        assertTrue(service.setPlotRights(LEADER, TEAM, shop, Rights.openBase(), false));
        assertTrue(service.can(STRANGER, OW, Chunks.pack(5, 5), Rights.Action.OPEN), "в магазине чужой открывает");
        assertFalse(service.can(STRANGER, OW, Chunks.pack(5, 5), Rights.Action.BUILD), "но не строит");
        assertFalse(service.can(STRANGER, OW, Chunks.pack(0, 0), Rights.Action.OPEN), "на базе по-прежнему нельзя");
        assertTrue(data.land(TEAM).mixedRights());
        assertNotNull(ClaimData.load(data.save(), settings.defaultRights).land(TEAM).plots.get(shop).rights, "права участка в файле");
        // разрез: обе части с правами магазина
        service.claim(LEADER, TEAM, OW, one(5, 6), false);
        service.claim(LEADER, TEAM, OW, one(5, 7), false);
        assertEquals(shop, data.get(OW, Chunks.pack(5, 7)).plot(), "пристроенное входит в магазин");
        service.release(LEADER, TEAM, OW, one(5, 6), false);
        now += 60_000;
        service.tick();
        assertNotEquals(data.get(OW, Chunks.pack(5, 5)).plot(), data.get(OW, Chunks.pack(5, 7)).plot(), "участок разрезан");
        assertTrue(service.can(STRANGER, OW, Chunks.pack(5, 7), Rights.Action.OPEN), "отрезанная часть с теми же правами");
        assertTrue(service.can(STRANGER, OW, Chunks.pack(5, 5), Rights.Action.OPEN));
        assertTrue(service.setPlotRights(LEADER, TEAM, data.get(OW, Chunks.pack(5, 5)).plot(), null, false));
        assertFalse(service.can(STRANGER, OW, Chunks.pack(5, 5), Rights.Action.OPEN), "права команды вернулись");
    }

    /** Передача и аренда участка: лимит получателя, аренда возвращается по сроку, арендатор не освобождает. */
    @Test
    void plotHandOverAndLease() {
        long day = 86_400_000L;
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false);
        LongList plot = service.plotChunks(TEAM, data.get(OW, Chunks.pack(0, 0)).plot());
        assertEquals(9, plot.size());
        settings.claimsPerTeam = 5;
        assertEquals(-1, service.handOver(TEAM, OTHER, OW, plot, 0, "Ферма"), "у получателя нет места");
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)));
        settings.claimsPerTeam = 500;
        assertEquals(9, service.handOver(TEAM, OTHER, OW, plot, now + 3 * day, "Ферма"));
        assertEquals(OTHER, data.owner(OW, Chunks.pack(0, 0)));
        assertEquals("Ферма", service.plot(OTHER, data.get(OW, Chunks.pack(0, 0)).plot()).name, "имя участка у арендатора");
        assertEquals(0, service.release(ALLY, OTHER, OW, one(0, 0), false).done, "арендатор не освобождает");
        assertEquals(1, service.leases(TEAM).size());
        assertTrue(ClaimData.load(data.save(), settings.defaultRights).leases().size() == 1, "аренда переживает перезапуск");
        assertEquals(0, service.handOver(OTHER, STRANGER, OW, plot, 0, ""), "арендатор дальше не передаёт");
        now += 3 * day + 1;
        service.leaseTick();
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)), "по сроку участок вернулся");
        assertTrue(service.leases(TEAM).isEmpty());
        // насовсем
        assertEquals(9, service.handOver(TEAM, OTHER, OW, plot, 0, ""));
        assertEquals(1, service.release(ALLY, OTHER, OW, one(0, 0), false).done, "своё теперь можно освобождать");
    }

    static final UUID THIRD = UUID.fromString("00000000-0000-0000-0000-0000000000cc");
    static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000006");

    /** TEAM занимает девять чанков и сдаёт их {@code tenant} на {@code days} дней. */
    private LongList lend(UUID tenant, int days) {
        LongList plot = Chunks.square(0, 0, 1);
        service.claim(LEADER, TEAM, OW, plot, false);
        assertEquals(9, service.handOver(TEAM, tenant, OW, plot, now + days * 86_400_000L, "Ферма"));
        return plot;
    }

    private void leaseEnds(int days) {
        now += days * 86_400_000L + 1;
        service.leaseTick();
    }

    private int owned(UUID team, LongList chunks) {
        int n = 0;
        for (long c : chunks) if (team.equals(data.owner(OW, c))) n++;
        return n;
    }

    /** Участок возвращается из аренды со своим именем и своими правами. */
    @Test
    void leaseKeepsNameAndRights() {
        LongList plot = Chunks.square(0, 0, 1);
        long c = Chunks.pack(0, 0);
        service.claim(LEADER, TEAM, OW, plot, false);
        int id = data.get(OW, c).plot();
        assertTrue(service.renamePlot(LEADER, TEAM, id, "Дом", false));
        assertTrue(service.setPlotRights(LEADER, TEAM, id, Rights.openBase(), false));
        assertEquals(9, service.handOver(TEAM, OTHER, OW, plot, now + 86_400_000L, "Дом"));
        assertFalse(service.can(STRANGER, OW, c, Rights.Action.OPEN), "у арендатора права его команды");
        leaseEnds(1);
        assertEquals("Дом", service.plotAt(OW, c).name);
        assertTrue(service.can(STRANGER, OW, c, Rights.Action.OPEN), "права участка вернулись");
        assertFalse(service.can(STRANGER, OW, c, Rights.Action.BUILD));
    }

    /** Безымянный участок не получает имени из предложения; у записи до 0.2.17 настоящего имени нет, берётся имя из неё. */
    @Test
    void leaseNameOfUnnamedPlotAndOldRecord() {
        lend(OTHER, 1);
        leaseEnds(1);
        assertEquals("", service.plotAt(OW, Chunks.pack(0, 0)).name);
        lend(OTHER, 1);
        data.leases().getCompound(0).remove("was");
        leaseEnds(1);
        assertEquals("Ферма", service.plotAt(OW, Chunks.pack(0, 0)).name);
    }

    /** Арендатор вступил в другую команду и отдал ей личную землю: срок аренды идёт у команды, участок вернётся хозяину. */
    @Test
    void leaseFollowsPersonalLand() {
        LongList plot = lend(TENANT, 7);
        service.claim(TENANT, TENANT, OW, one(40, 40), false);
        teams.join(OTHER, TENANT, "member");
        assertTrue(service.joined(OTHER, TENANT));
        assertEquals(9, owned(OTHER, plot));
        assertEquals(0, service.release(ALLY, OTHER, OW, plot, false).done, "чужое не освободить");
        assertEquals(0, service.handOver(OTHER, STRANGER, OW, plot, 0, ""), "и не передать");
        assertEquals(1, service.broughtBy(OTHER, TENANT).get(OW).size(), "снятое в аренду личным не станет");
        leaseEnds(7);
        assertEquals(9, owned(TEAM, plot));
        assertTrue(service.leases(TEAM).isEmpty());
    }

    /** Арендатор вступил к самому хозяину: участок дома, аренды больше нет. */
    @Test
    void leaseEndsWhenTenantJoinsOwner() {
        LongList plot = lend(TENANT, 7);
        teams.join(TEAM, TENANT, "member");
        assertTrue(service.joined(TEAM, TENANT));
        assertEquals(9, owned(TEAM, plot));
        assertTrue(service.leases(TEAM).isEmpty());
        assertTrue(service.broughtBy(TEAM, TENANT).isEmpty(), "земля команды, игрок её не приносил");
    }

    @Test
    void leaseSurvivesTenantMerge() {
        LongList plot = lend(OTHER, 7);
        service.merged(OTHER, THIRD);
        assertEquals(0, service.release(null, THIRD, OW, plot, false).done);
        leaseEnds(7);
        assertEquals(9, owned(TEAM, plot));
    }

    @Test
    void leaseSurvivesOwnerMerge() {
        LongList plot = lend(OTHER, 7);
        service.merged(TEAM, THIRD);
        leaseEnds(7);
        assertEquals(9, owned(THIRD, plot));
    }

    /** Отмена слияния: аренда снова между прежними командами, кто бы ни влился. */
    @Test
    void mergeUndoRestoresLeases() {
        LongList plot = lend(OTHER, 7);
        service.merged(OTHER, THIRD);
        service.mergeUndone(OTHER, THIRD);
        assertEquals(9, owned(OTHER, plot));
        service.merged(TEAM, THIRD);
        service.mergeUndone(TEAM, THIRD);
        // хозяин и арендатор слились друг с другом и передумали
        service.merged(TEAM, OTHER);
        assertTrue(service.leases(OTHER).isEmpty(), "своя земля не аренда");
        service.mergeUndone(TEAM, OTHER);
        assertEquals(1, service.leases(TEAM).size());
        service.merged(OTHER, TEAM);
        service.mergeUndone(OTHER, TEAM);
        assertEquals(9, owned(OTHER, plot), "до срока участок у арендатора");
        leaseEnds(7);
        assertEquals(9, owned(TEAM, plot));
        assertTrue(data.leases().isEmpty());
    }

    /** Аренда кончилась за те 30 секунд, пока слияние можно отменить: участок у того, чьим был. */
    @Test
    void leaseEndsBeforeMergeUndo() {
        LongList plot = lend(OTHER, 7);
        service.merged(TEAM, THIRD);
        leaseEnds(7);
        assertEquals(9, owned(THIRD, plot));
        service.mergeUndone(TEAM, THIRD);
        assertEquals(9, owned(TEAM, plot), "хозяин вливался: участок ушёл с ним обратно");

        assertEquals(9, service.handOver(TEAM, OTHER, OW, plot, now + 86_400_000L, ""));
        service.merged(OTHER, TEAM);
        assertEquals(9, owned(TEAM, plot));
        service.mergeUndone(OTHER, TEAM);
        leaseEnds(1);
        assertEquals(9, owned(TEAM, plot));

        assertEquals(9, service.handOver(TEAM, THIRD, OW, plot, now + 86_400_000L, ""));
        service.merged(THIRD, OTHER);
        leaseEnds(1);
        service.mergeUndone(THIRD, OTHER);
        assertEquals(9, owned(TEAM, plot), "вливался арендатор: участок остаётся у хозяина");
    }

    /** Участок, который сдали за те же 30 секунд, после отмены слияния вернётся той команде, чья это земля. */
    @Test
    void leaseMadeBeforeMergeUndo() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        service.claim(ALLY, OTHER, OW, one(1, 0), false);
        service.merged(OTHER, TEAM);
        LongList both = new LongArrayList(new long[] {Chunks.pack(0, 0), Chunks.pack(1, 0)});
        assertEquals(2, service.handOver(TEAM, THIRD, OW, both, now + 86_400_000L, ""));
        service.mergeUndone(OTHER, TEAM);
        assertEquals(2, owned(THIRD, both));
        leaseEnds(1);
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)));
        assertEquals(OTHER, data.owner(OW, Chunks.pack(1, 0)));
    }

    /** Арендатор распустил команду: участок сразу у хозяина и не освобождается. */
    @Test
    void tenantDisbands() {
        LongList plot = lend(OTHER, 30);
        service.disbanded(OTHER, "Other");
        assertEquals(9, owned(TEAM, plot));
        assertEquals(0, service.releasing(TEAM)[0]);
        now += ClaimService.WEEK_MS + 1;
        service.tick();
        assertEquals(9, owned(TEAM, plot));
    }

    /** Хозяин распустил команду, пока участок сдан: до срока он у арендатора, потом освобождается через неделю, а не навсегда закрыт. */
    @Test
    void ownerDisbands() {
        LongList plot = lend(OTHER, 30);
        service.disbanded(TEAM, "Team");
        now += 20L * 86_400_000L;
        service.overLimitTick();
        assertEquals(9, owned(OTHER, plot));
        leaseEnds(10);
        assertEquals(9, owned(TEAM, plot));
        assertEquals(9, service.releasing(TEAM)[0]);
        service.tick();
        assertEquals(9, owned(TEAM, plot), "неделя ещё идёт");
        service.overLimitTick();
        assertEquals(1, data.archive().size(), "запись архива ждёт конца отсчёта");
        now += ClaimService.WEEK_MS + 1;
        service.tick();
        assertEquals(0, owned(TEAM, plot));
        service.overLimitTick();
        assertTrue(data.archive().isEmpty(), "запись архива больше не нужна");
    }

    /** Роспуск как в RYSTeams: лидер уходит первым, на каждого {@code onLeft}, потом {@code onDisbanded}. */
    private void disband(UUID team, UUID... order) {
        for (UUID p : order) {
            teams.leave(p);
            service.left(team, p);
        }
        service.disbanded(team, "Team");
    }

    /** Автор 24.12: бывшие участники всю неделю пользуются землёй, но не управляют ею; исключённый раньше и чужой нет. */
    @Test
    void formerMembersKeepAccess() {
        UUID kicked = UUID.fromString("00000000-0000-0000-0000-000000000007");
        teams.join(TEAM, kicked, "member");
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        long chunk = Chunks.pack(0, 0);
        boolean guestBuilds = service.can(GUEST, OW, chunk, Rights.Action.BUILD);
        teams.leave(kicked);
        service.left(TEAM, kicked);
        disband(TEAM, LEADER, MEMBER, GUEST);

        for (int restart = 0; restart < 2; restart++) {
            for (UUID who : List.of(LEADER, MEMBER)) {
                for (Rights.Action a : Rights.Action.values()) assertTrue(service.can(who, OW, chunk, a), who + " " + a);
                assertEquals(0, service.release(who, TEAM, OW, one(0, 0), false).done, "освобождать нельзя");
                assertEquals(-1, service.keep(who, TEAM, false), "и оставлять тоже");
                assertEquals(0, service.load(who, TEAM, OW, one(0, 0), true, false).done);
                assertEquals(0, service.claim(who, who, OW, one(0, 0), false).done, "занять себе до срока нельзя");
                assertFalse(service.editsRights(who, TEAM, false), "права не меняет");
            }
            assertEquals(guestBuilds, service.can(GUEST, OW, chunk, Rights.Action.BUILD), "гость остался гостем");
            assertEquals(Rights.Relation.OTHER, service.relation(kicked, TEAM), "исключён до роспуска");
            assertFalse(service.can(STRANGER, OW, chunk, Rights.Action.OPEN));
            // перезапуск сервера: состав читается из файла
            ClaimData read = ClaimData.load(data.save(), settings.defaultRights);
            data = read;
            service = new ClaimService(read, () -> settings, teams, () -> now, new ClaimService.Hooks() {});
        }
        now += ClaimService.WEEK_MS + 1;
        service.tick();
        assertNull(data.owner(OW, chunk));
        service.overLimitTick();
        assertEquals(Rights.Relation.OTHER, service.relation(MEMBER, TEAM), "отсчёт кончился");
        assertEquals(1, service.claim(MEMBER, MEMBER, OW, one(0, 0), false).done, "теперь землю можно занять");
    }

    /** Команда вернулась из архива: доступ снова только по составу команды. */
    @Test
    void restoredTeamDropsFormerMembers() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        disband(TEAM, LEADER, MEMBER, GUEST);
        assertEquals(Rights.Relation.TEAM, service.relation(MEMBER, TEAM));
        teams.join(TEAM, LEADER, "leader");
        assertEquals(1, service.restored(TEAM));
        assertEquals(Rights.Relation.TEAM, service.relation(LEADER, TEAM));
        assertEquals(Rights.Relation.OTHER, service.relation(MEMBER, TEAM), "он ушёл в другую команду и не вернулся");
        assertTrue(service.formerMembers(TEAM).isEmpty());
    }

    /** Строка о сроке: при роспуске и один раз при следующем входе, тоже после перезапуска. */
    @Test
    void formerMembersAreTold() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        disband(TEAM, LEADER, MEMBER, GUEST);
        assertEquals(java.util.Set.of(LEADER, MEMBER, GUEST), service.formerMembers(TEAM));
        assertEquals(java.util.Map.of(TEAM, 7), service.leavingLand(MEMBER, false));
        now += 2L * 86_400_000L;
        assertEquals(java.util.Map.of(TEAM, 5), service.leavingLand(MEMBER, true));
        assertTrue(service.leavingLand(MEMBER, true).isEmpty(), "второй раз не говорим");
        ClaimService again = new ClaimService(ClaimData.load(data.save(), settings.defaultRights), () -> settings, teams, () -> now, new ClaimService.Hooks() {});
        assertTrue(again.leavingLand(MEMBER, true).isEmpty());
        assertEquals(java.util.Map.of(TEAM, 5), again.leavingLand(LEADER, true));
        assertTrue(service.leavingLand(STRANGER, true).isEmpty());
    }

    /** Файл 0.2.14: в записи архива нет состава, она читается, земля закрыта, как и была. */
    @Test
    void archiveWithoutMembers() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        disband(TEAM, LEADER, MEMBER, GUEST);
        ((net.minecraft.nbt.CompoundTag) data.archive().get(0)).remove("members");
        ClaimService old = new ClaimService(ClaimData.load(data.save(), settings.defaultRights), () -> settings, teams, () -> now, new ClaimService.Hooks() {});
        assertEquals(Rights.Relation.OTHER, old.relation(MEMBER, TEAM));
        assertTrue(old.leavingLand(MEMBER, true).isEmpty());
        assertEquals(1, old.restored(TEAM));
    }

    /** Команда хозяина вернулась из архива раньше, чем земля освободилась: вернувшийся из аренды участок тоже её. */
    @Test
    void ownerRestoredAfterLease() {
        LongList plot = lend(OTHER, 2);
        service.disbanded(TEAM, "Team");
        leaseEnds(2);
        assertEquals(9, service.releasing(TEAM)[0]);
        assertEquals(9, service.restored(TEAM));
        now += ClaimService.WEEK_MS * 2;
        service.tick();
        assertEquals(9, owned(TEAM, plot));
    }

    /** Земля сверх лимита и простой команды: своё освобождается, снятое в аренду ждёт срока. */
    @Test
    void overLimitAndIdleKeepLeased() {
        LongList plot = lend(OTHER, 60);
        service.claim(ALLY, OTHER, OW, Chunks.square(20, 20, 1), false);
        settings.claimsPerTeam = 5;
        service.merged(THIRD, OTHER);
        now += ClaimService.WEEK_MS + 1;
        service.overLimitTick();
        assertEquals(9, service.releasing(OTHER)[0], "только своё");
        for (long c : plot) assertFalse(data.get(OW, c).releasing());
        settings.idleUnclaimDays = 1;
        service.idleTick();
        now += 2L * 86_400_000L;
        service.idleTick();
        for (long c : plot) assertFalse(data.get(OW, c).releasing());
        settings.idleUnclaimDays = 0;
    }

    /** Лимит прогрузки не обойти передачей, арендой, личной землёй и слиянием: лишняя снимается, земля остаётся. */
    @Test
    void receivedLandKeepsForceLimit() {
        settings.forcePerTeam = 4;
        settings.forcePerMember = 0;
        LongList mine = Chunks.square(0, 0, 1), theirs = Chunks.square(20, 20, 1), own = Chunks.square(40, 40, 1);
        service.claim(LEADER, TEAM, OW, mine, false);
        service.claim(ALLY, OTHER, OW, theirs, false);
        assertEquals(4, service.load(LEADER, TEAM, OW, mine, true, false).done);
        assertEquals(2, service.load(ALLY, OTHER, OW, new LongArrayList(theirs.subList(0, 2)), true, false).done);
        // передача: у получателя было место на две
        assertEquals(9, service.handOver(TEAM, OTHER, OW, mine, now + 86_400_000L, ""));
        assertEquals(4, data.forced(OTHER));
        assertEquals(0, data.forced(TEAM));
        assertEquals(9, owned(OTHER, mine), "земля на месте");
        for (long c : theirs.subList(0, 2)) assertTrue(data.get(OW, c).force(), "своя прогрузка получателя не тронута");
        // возврат из аренды: хозяин за это время занял лимит
        service.claim(LEADER, TEAM, OW, own, false);
        assertEquals(4, service.load(LEADER, TEAM, OW, own, true, false).done);
        leaseEnds(1);
        assertEquals(9, owned(TEAM, mine));
        assertEquals(4, data.forced(TEAM));
        // личная земля
        LongList personal = Chunks.square(60, 60, 1);
        service.claim(TENANT, TENANT, OW, personal, false);
        assertEquals(4, service.load(TENANT, TENANT, OW, personal, true, false).done);
        teams.join(TEAM, TENANT, "member");
        assertTrue(service.joined(TEAM, TENANT));
        assertEquals(4, data.forced(TEAM));
        assertEquals(9, owned(TEAM, personal));
    }

    /** Слияние снимает лишнюю прогрузку, отмена возвращает её, но не больше, чем было. */
    @Test
    void mergeForceLimitAndUndo() {
        settings.forcePerTeam = 4;
        settings.forcePerMember = 0;
        LongList mine = Chunks.square(0, 0, 1), theirs = Chunks.square(20, 20, 1);
        service.claim(LEADER, TEAM, OW, mine, false);
        service.claim(ALLY, OTHER, OW, theirs, false);
        service.load(LEADER, TEAM, OW, mine, true, false);
        service.load(ALLY, OTHER, OW, theirs, true, false);
        service.merged(OTHER, TEAM);
        assertEquals(4, data.forced(TEAM));
        assertEquals(9, owned(TEAM, theirs));
        for (long c : mine.subList(0, 4)) assertTrue(data.get(OW, c).force(), "своя прогрузка принимающей не тронута");
        service.mergeUndone(OTHER, TEAM);
        assertEquals(4, data.forced(TEAM));
        assertEquals(4, data.forced(OTHER));
        for (long c : theirs.subList(0, 4)) assertTrue(data.get(OW, c).force());
    }

    /** Буфер: чужая команда не занимает ближе N чанков, оператор может, своя земля буфера не держит. */
    @Test
    void bufferKeepsStrangersAway() {
        settings.bufferChunks = 2;
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        var r = service.claim(ALLY, OTHER, OW, one(2, 0), false);
        assertEquals(0, r.done, "в 2 чанках нельзя");
        assertEquals(1, r.skipped.get(ClaimService.Skip.BUFFER));
        assertEquals(1, service.claim(ALLY, OTHER, OW, one(3, 0), false).done, "в 3 чанках можно");
        assertEquals(1, service.claim(LEADER, TEAM, OW, one(0, -1), false).done, "у своей земли буфера нет");
        assertEquals(0, service.claim(LEADER, TEAM, OW, one(1, 0), false).done, "буфер держит и в обратную сторону: рядом с чужой");
        assertEquals(1, service.claim(null, OTHER, OW, one(0, 2), true).done, "оператор может");
        settings.bufferChunks = 0;
    }

    /** Сниженный лимит без слияния землю не отнимает (перепроверка 18.11, пункт 3). */
    @Test
    void lowerLimitDoesNotRelease() {
        service.claim(LEADER, TEAM, OW, Chunks.square(0, 0, 1), false); // 9
        settings.claimsPerTeam = 4;
        service.overLimitTick();
        assertEquals(0, data.land(TEAM).overSince, "отсчёт не ставится");
        now += ClaimService.WEEK_MS * 2;
        service.overLimitTick();
        assertEquals(0, service.releasing(TEAM)[0], "через две недели ничего не освобождается");
        assertEquals(0, service.claim(LEADER, TEAM, OW, one(30, 30), false).done, "но занимать новое нельзя");
    }

    static final UUID FRESH = UUID.fromString("00000000-0000-0000-0000-0000000000f1");

    /** Игрок на новом UUID: личная земля с правами, прогрузкой, добавкой, доступами и арендой; земля команды на месте. */
    @Test
    void movedPlayerKeepsLand() {
        service.claim(MEMBER, MEMBER, OW, Chunks.square(20, 20, 1), true);
        service.load(MEMBER, MEMBER, OW, one(20, 20), true, true);
        service.applyPreset(MEMBER, Rights.Preset.OPEN);
        service.trust(MEMBER, STRANGER, true);
        service.trust(OTHER, MEMBER, true);
        service.addPlayerBonus(MEMBER, 100, 5);
        service.claim(MEMBER, TEAM, OW, one(0, 0), false);
        assertEquals(9, service.handOver(MEMBER, OTHER, OW, Chunks.square(20, 20, 1), now + 86_400_000L, "Ферма"));
        Rights rights = data.land(MEMBER).rights.copy();
        ClaimService.Traces t = service.traces(MEMBER);
        assertEquals(new ClaimService.Traces(0, 0, 100, 5, 1, 1, t.authored(), 0), t);
        assertTrue(t.authored() >= 1);

        teams.leave(MEMBER).join(TEAM, FRESH, "member");
        assertEquals(0, service.movePlayer(MEMBER, FRESH));
        assertTrue(service.traces(MEMBER).none(), "повтор переносить нечего");
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)));
        assertEquals(FRESH, data.get(OW, Chunks.pack(0, 0)).by());
        assertEquals(100, data.bonus(FRESH).claims);
        assertTrue(data.land(OTHER).trusted.contains(FRESH) && !data.land(OTHER).trusted.contains(MEMBER));
        assertTrue(data.land(FRESH).trusted.contains(STRANGER));
        assertEquals(rights, data.land(FRESH).rights);
        // срок аренды кончился: участок возвращается новому, а не в никуда
        leaseEnds(1);
        assertEquals(9, data.claimed(FRESH));
        assertEquals(0, data.claimed(MEMBER));

        // данные переживают запись, старого в файле нет
        assertFalse(data.save().toString().contains(MEMBER.toString()));
    }

    /** У нового своя земля: обе остаются, сундуки старого открыты только тем, кому были. */
    @Test
    void movedLandKeepsItsRights() {
        service.claim(MEMBER, MEMBER, OW, one(20, 20), true);
        service.applyPreset(MEMBER, Rights.Preset.OPEN);
        service.claim(FRESH, FRESH, OW, one(40, 40), false);
        service.applyPreset(FRESH, Rights.Preset.TEAM);
        assertTrue(service.can(STRANGER, OW, Chunks.pack(20, 20), Rights.Action.OPEN));
        service.movePlayer(MEMBER, FRESH);
        assertEquals(2, data.claimed(FRESH));
        assertTrue(service.can(STRANGER, OW, Chunks.pack(20, 20), Rights.Action.OPEN), "как было у старого");
        assertFalse(service.can(STRANGER, OW, Chunks.pack(40, 40), Rights.Action.OPEN), "своё нового не открылось");
        assertEquals(0, data.land(FRESH).overSince, "отсчёт на лишнее не ставится");
    }

    /** Прежняя команда нового из одного: земля и прогрузка идут команде переезжающего до лимита, остаток освобождается. */
    @Test
    void goneTeamLandIsInherited() {
        teams.team(THIRD, FRESH);
        settings.claimsPerTeam = 10;
        settings.claimsPerMember = 0;
        settings.forcePerTeam = 2;
        settings.forcePerMember = 0;
        service.claim(LEADER, TEAM, OW, Chunks.square(100, 100, 1), true); // 9 из 10 + 4 добавки
        service.load(LEADER, TEAM, OW, one(100, 100), true, true);
        service.addPlayerBonus(MEMBER, 4, 0);
        service.claim(FRESH, THIRD, OW, Chunks.square(0, 0, 1), true);
        service.renamePlot(null, THIRD, data.get(OW, Chunks.pack(0, 0)).plot(), "База", true);
        for (int x : new int[] {-1, 1}) service.load(FRESH, THIRD, OW, one(x, 0), true, true);
        String before = data.save().toString();
        ClaimService.Heritage h = service.heritage(THIRD, TEAM, MEMBER, FRESH);
        assertEquals(before, data.save().toString(), "показ ничего не меняет");
        assertEquals(List.of(5, 1, 4, 1, 0), List.of(h.claims(), h.forced(), h.freed(), h.unforced(), h.returned()));

        teams.leave(MEMBER).leave(FRESH).join(TEAM, FRESH, "member");
        service.movePlayer(MEMBER, FRESH);
        ClaimService.Heritage done = service.inherit(THIRD, TEAM, FRESH, "Beta");
        assertEquals(List.of(h.claims(), h.forced(), h.freed(), h.unforced()), List.of(done.claims(), done.forced(), done.freed(), done.unforced()), "сделано то, что показано");
        assertEquals(14, data.claimed(TEAM));
        assertEquals(2, data.forced(TEAM));
        assertEquals(TEAM, data.owner(OW, Chunks.pack(-1, 0)), "прогруженное первым");
        assertEquals("База", service.plotAt(OW, Chunks.pack(-1, 0)).name);
        assertEquals(0, data.forced(THIRD), "ушедшая команда мир не держит");
        assertEquals(4, service.releasing(THIRD)[0]);
        now += ClaimService.WEEK_MS + 1;
        service.tick();
        assertEquals(0, data.claimed(THIRD), "ничего не осталось занятым");
        assertEquals(14, data.claimed(TEAM));
    }

    /** Аренда прежней команды: снятое возвращается хозяину, сданное по сроку приходит принявшей команде. */
    @Test
    void goneTeamLeasesFindOwners() {
        teams.team(THIRD, FRESH);
        service.claim(ALLY, OTHER, OW, one(50, 50), true);
        assertEquals(1, service.handOver(OTHER, THIRD, OW, one(50, 50), now + 86_400_000L, ""));
        service.claim(FRESH, THIRD, OW, one(0, 0), true);
        assertEquals(1, service.handOver(THIRD, OTHER, OW, one(0, 0), now + 86_400_000L, ""));
        assertEquals(1, service.heritage(THIRD, TEAM, MEMBER, FRESH).returned());
        teams.leave(MEMBER).leave(FRESH).join(TEAM, FRESH, "member");
        service.movePlayer(MEMBER, FRESH);
        service.inherit(THIRD, TEAM, FRESH, "Beta");
        assertEquals(OTHER, data.owner(OW, Chunks.pack(50, 50)));
        leaseEnds(1);
        assertEquals(TEAM, data.owner(OW, Chunks.pack(0, 0)));
        assertEquals(0, data.claimed(THIRD));
    }

    /** Состав распавшейся команды идёт за игроком: земля до конца отсчёта для него своя. */
    @Test
    void movedFormerMemberKeepsAccess() {
        service.claim(LEADER, TEAM, OW, one(0, 0), false);
        disband(TEAM, LEADER, MEMBER, GUEST);
        assertEquals(1, service.traces(MEMBER).records());
        service.movePlayer(MEMBER, FRESH);
        assertTrue(service.can(FRESH, OW, Chunks.pack(0, 0), Rights.Action.BUILD));
        assertFalse(service.can(MEMBER, OW, Chunks.pack(0, 0), Rights.Action.BUILD));
    }

    @Test
    void serverLandName() {
        assertFalse(works.repka.rysclaims.data.ServerLand.named(null));
        assertFalse(works.repka.rysclaims.data.ServerLand.named("Server"), "запись мода без своего имени");
        assertTrue(works.repka.rysclaims.data.ServerLand.named("Спавн"));
    }
}
