package works.repka.rysclaims.server;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.EntityMobGriefingEvent;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingDestroyBlockEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;
import org.jetbrains.annotations.Nullable;
import works.repka.rysclaims.RYSClaims;
import works.repka.rysclaims.compat.gravestone.Graves;
import works.repka.rysclaims.compat.sable.SableLand;
import works.repka.rysclaims.data.Chunks;
import works.repka.rysclaims.data.FakeProfiles;
import works.repka.rysclaims.net.ClaimsNet;
import works.repka.rysclaims.data.Rights;
import works.repka.rysclaims.data.Settings;
import works.repka.rysclaims.data.TeamLand;

/**
 * Защита событиями NeoForge (план, раздел 11, строки 1–6, 8–20, 29). Одна проверка {@link ClaimService#can} для игроков и
 * {@link ClaimService#canMachine} для фейковых игроков: место фейкового игрока не доверяем (R0: спавн, под миром, чужая
 * машина), машина судится профилем, списком имён команды и переключателем «Машины снаружи».
 *
 * <p>Каждый обработчик сначала выходит дёшево: сервер земли не запущен, в измерении нет земли (и свободная земля открыта).
 * Жидкость, огонь и молния без игрока живут в {@link Borders} (перехваты {@code mixin/}), машины мимо событий в
 * {@link Machines}. Каждый отказ игроку или машине уходит в {@link DenyLog} хозяев земли и, игроку, пакетом
 * {@link ClaimsNet.Denied} (или строкой над хотбаром, если у клиента нет канала).
 */
public final class Protection {
    public static final TagKey<Block> USE = TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(RYSClaims.MODID, "use"));
    public static final TagKey<Block> FREE = TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(RYSClaims.MODID, "free"));
    public static final TagKey<Item> BUILD_ITEMS = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(RYSClaims.MODID, "build_items"));

    /** Когда игроку последний раз показали отказ: строка над хотбаром не чаще раза в секунду. */
    private static final Map<UUID, Long> LAST_DENY = new HashMap<>();

    private Protection() {}

    public static void register(IEventBus bus) {
        bus.addListener(EventPriority.HIGH, BlockEvent.BreakEvent.class, Protection::onBreak);
        bus.addListener(EventPriority.HIGH, BlockEvent.EntityPlaceEvent.class, Protection::onPlace);
        bus.addListener(EventPriority.HIGH, PlayerInteractEvent.LeftClickBlock.class, Protection::onLeftClick);
        bus.addListener(EventPriority.HIGH, PlayerInteractEvent.RightClickBlock.class, Protection::onRightClickBlock);
        bus.addListener(EventPriority.HIGH, PlayerInteractEvent.RightClickItem.class, Protection::onRightClickItem);
        bus.addListener(EventPriority.HIGH, BlockEvent.BlockToolModificationEvent.class, Protection::onTool);
        bus.addListener(EventPriority.HIGH, PlayerInteractEvent.EntityInteract.class, e -> {
            if (!entityAllowed(e.getEntity(), e.getTarget())) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGH, PlayerInteractEvent.EntityInteractSpecific.class, e -> {
            if (!entityAllowed(e.getEntity(), e.getTarget())) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGH, AttackEntityEvent.class, e -> {
            if (!(e.getTarget() instanceof Player) && !entityAllowed(e.getEntity(), e.getTarget())) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGH, LivingIncomingDamageEvent.class, Protection::onDamage);
        bus.addListener(EventPriority.HIGH, BlockEvent.FarmlandTrampleEvent.class, Protection::onTrample);
        bus.addListener(EventPriority.HIGH, ProjectileImpactEvent.class, Protection::onProjectile);
        bus.addListener(EventPriority.LOW, net.neoforged.neoforge.event.entity.EntityJoinLevelEvent.class, Protection::onJoinLevel);
        bus.addListener(EventPriority.HIGH, ExplosionEvent.Detonate.class, Protection::onDetonate);
        bus.addListener(EventPriority.LOW, EntityMobGriefingEvent.class, Protection::onMobGrief);
        bus.addListener(EventPriority.HIGH, LivingDestroyBlockEvent.class, e -> {
            if (!mobMayGrief(e.getEntity(), e.getEntity().level(), e.getPos())) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGH, PistonEvent.Pre.class, Protection::onPiston);
        bus.addListener(EventPriority.HIGH, BlockEvent.FluidPlaceBlockEvent.class, Protection::onFluidPlace);
        cannons(bus);
    }

    /**
     * Create Big Cannons: своё отменяемое событие {@code ProjectileDamageEvent(level, pos)} перед порчей блока снарядом и
     * взрывом снаряда (R0, раздел 2; позиция уже переведена из постройки Sable в мир). Хозяина в событии нет: на земле
     * команды это взрыв без хозяина, а центр неизвестен, поэтому ломать можно только при настройке «всегда». Без CBC ничего
     * не регистрируется: класс ищется по имени.
     */
    @SuppressWarnings("unchecked")
    private static void cannons(IEventBus bus) {
        Class<Event> type;
        java.lang.reflect.Method getLevel, getPos;
        try {
            type = (Class<Event>) Class.forName("rbasamoyai.createbigcannons.events.ProjectileDamageEvent");
            getLevel = type.getMethod("getLevel");
            getPos = type.getMethod("getPos");
        } catch (ReflectiveOperationException | LinkageError e) {
            return;
        }
        bus.addListener(EventPriority.HIGH, false, type, e -> {
            try {
                if (e instanceof ICancellableEvent c && getLevel.invoke(e) instanceof Level level && getPos.invoke(e) instanceof BlockPos pos
                    && !cannonMay(level, pos)) {
                    c.setCanceled(true);
                }
            } catch (ReflectiveOperationException ignored) {
                // другой CBC: событие не трогаем
            }
        });
        RYSClaims.LOG.info("RYSClaims: Create Big Cannons projectile protection enabled");
    }

    /** Снаряд без хозяина ломает блок: ничья земля всегда, земля команды только при настройке «всегда». */
    public static boolean cannonMay(Level level, BlockPos pos) {
        ClaimService s = service(level);
        if (s == null || !s.settings().protection) return true;
        String dim = Loader.id(level.dimension());
        if (!s.data().anyIn(dim)) return true;
        BlockPos w = SableLand.toWorld(level, pos);
        if (s.data().owner(dim, Chunks.pack(w.getX() >> 4, w.getZ() >> 4)) == null) return true;
        return s.settings().ownerless == Settings.Ownerless.ALWAYS;
    }

    // ---- общая проверка ----

    private static @Nullable ClaimService service(Level level) {
        if (!(level instanceof ServerLevel) || !ClaimsServer.running()) return null;
        return ClaimsServer.service();
    }

    /** Есть ли что проверять в этом измерении: земля или закрытая свободная земля. */
    private static boolean relevant(ClaimService s, String dim) {
        return s.data().anyIn(dim) || s.settings().wildernessClosed(dim);
    }

    /** Может ли игрок (или фейковый игрок) сделать действие в точке. */
    public static boolean allowed(@Nullable Player player, Level level, BlockPos pos, Rights.Action action) {
        if (player == null) return true;
        ClaimService s = service(level);
        if (s == null) return true;
        String dim = Loader.id(level.dimension());
        BlockPos world = SableLand.toWorld(level, pos);
        if (world != pos && homeAllows(s, level, pos, player)) return true;
        if (!relevant(s, dim)) return true;
        long chunk = Chunks.pack(world.getX() >> 4, world.getZ() >> 4);
        if (player instanceof FakePlayer fake) return machine(s, fake, dim, Machines.tickingChunk(level), chunk, action);
        return s.can(player.getUUID(), dim, chunk, action);
    }

    /**
     * Блок постройки Sable: игрок команды-дома может всё (план, раздел 11, строка 34), машина с профилем участника дома
     * тоже. Иначе решают права земли под постройкой.
     */
    private static boolean homeAllows(ClaimService s, Level level, BlockPos pos, Player player) {
        UUID home = SableLand.home(level, pos);
        if (home == null) return false;
        if (player instanceof FakePlayer && !s.flag(home, TeamLand.Flag.MACHINES_PROFILE)) return false;
        return s.relation(player.getUUID(), home) == Rights.Relation.TEAM;
    }

    /**
     * Фейковый игрок (разбор фейков 20.11): {@link ClaimService#canFake}. Хозяин это его UUID, кроме общих профилей модов
     * ({@link FakeProfiles}); место это тикающая блок-сущность ({@code from}), позиции самого фейка не верим.
     */
    static boolean machine(ClaimService s, FakePlayer fake, String dim, long from, long chunk, Rights.Action action) {
        if (Machines.vouched()) return true;
        return s.canFake(dim, from, FakeProfiles.owner(fake.getUUID()), fake.getGameProfile().getName(), chunk, action);
    }

    /** Отказ: в журнал хозяев земли и, живому игроку, причина не чаще раза в секунду. */
    private static void deny(@Nullable Player player, Level level, BlockPos pos, Rights.Action action) {
        if (player == null) return;
        ClaimService s = service(level);
        if (s == null) return;
        String dim = Loader.id(level.dimension());
        BlockPos world = SableLand.toWorld(level, pos);
        long chunk = Chunks.pack(world.getX() >> 4, world.getZ() >> 4);
        boolean fake = player instanceof FakePlayer;
        ClaimService.Reason reason = fake ? ClaimService.Reason.MACHINE : s.reason(player.getUUID(), dim, chunk, action);
        if (reason == ClaimService.Reason.GUEST && action != Rights.Action.BUILD) reason = ClaimService.Reason.of(action);
        UUID owner = s.data().owner(dim, chunk);
        if (owner != null) {
            DenyLog log = ClaimsServer.log();
            String name = player.getGameProfile().getName();
            if (fake) {
                // в журнале видно, какая машина: тип и место тикающей блок-сущности, иначе только имя фейка
                String at = Machines.tickingName(level);
                if (at != null) name = at + " (" + name + ")";
            }
            if (log != null) log.add(owner, player.getUUID(), name, fake, reason, dim, world.getX(), world.getY(), world.getZ());
            if (!fake) Alerts.denied(s, owner, player.getUUID(), player.getGameProfile().getName(), reason, dim, world);
        }
        if (!fake && player instanceof ServerPlayer sp) feedback(s, sp, reason, owner);
    }

    /**
     * Отказ без игрока-виновника (разборка постройки): причина у прицела игроку {@code actor}, а без него всем игрокам в 16
     * блоках от {@code pos} (не чаще раза в секунду каждому).
     */
    public static void tellNear(Level level, BlockPos pos, ClaimService.Reason reason, @Nullable UUID owner, @Nullable Player actor) {
        ClaimService s = service(level);
        if (s == null) return;
        if (actor instanceof ServerPlayer sp && !(actor instanceof FakePlayer)) {
            feedback(s, sp, reason, owner);
            return;
        }
        for (Player p : level.players()) {
            if (p instanceof ServerPlayer sp && !(p instanceof FakePlayer) && p.blockPosition().closerThan(pos, 16)) feedback(s, sp, reason, owner);
        }
    }

    /** Причина у прицела (пакет {@code Denied}) или строкой над хотбаром, если у клиента нет канала. */
    static void feedback(ClaimService s, ServerPlayer sp, ClaimService.Reason reason, @Nullable UUID owner) {
        long now = System.currentTimeMillis();
        Long last = LAST_DENY.get(sp.getUUID());
        if (last != null && now - last < 1000) return;
        LAST_DENY.put(sp.getUUID(), now);
        if (ClaimsNet.accepts(sp)) {
            ClaimsNet.denied(sp, reason.key(), owner == null ? "" : ownerName(s, sp.getUUID(), owner));
            return;
        }
        sp.displayClientMessage(Msg.t("deny." + reason.key(), fallback(reason)), true);
    }

    /** Имя хозяина для игрока: скрытая земля уходит чужому без имени (план, раздел 9.2, «Скрытая земля»). */
    static String ownerName(ClaimService s, UUID viewer, UUID owner) {
        TeamLand land = s.data().land(owner);
        Rights.Relation rel = s.relation(viewer, owner);
        if (land != null) {
            if (land.visibility == TeamLand.Visibility.TEAM && rel != Rights.Relation.TEAM) return "";
            if (land.visibility == TeamLand.Visibility.ALLIES && rel == Rights.Relation.OTHER) return "";
        }
        return Commands.wireName(s, owner);
    }

    static String fallback(ClaimService.Reason reason) {
        return switch (reason) {
            case BUILD -> "You cannot build here";
            case OPEN -> "You cannot open this here";
            case USE -> "You cannot use this here";
            case ENTITY -> "You cannot touch this here";
            case FLUID -> "You cannot pour fluids here";
            case PVP -> "Combat is off here";
            case GUEST -> "Guests do not build here";
            case WILDERNESS -> "You can build only on your land";
            case MACHINE -> "Machines are not allowed here";
            case EXPLOSION -> "Explosions do not break blocks here";
            case OPERATOR -> "Operator edit";
            case GRAVE -> "Took back own grave";
            case DISASSEMBLE -> "The structure cannot be disassembled: blocks would land on someone else's land";
        };
    }

    /**
     * Скрыто ли от игрока содержимое блок-сущности или сущности (Jade и подобные подсказки): null значит «можно смотреть»,
     * иначе имя хозяев земли для игрока (пустое, если земля от него скрыта). Свободная земля не скрывает. Без журнала и замка: подсказка спрашивает
     * каждые полсекунды. Блок судится тем же правом, что правый клик (тег {@code free} открыт, {@code use} это «Двери»),
     * сущность правом «Животные, рамки, стойки» (монстры, игроки и свои питомцы открыты).
     */
    public static @Nullable String hiddenFrom(@Nullable Player player, Level level, @Nullable BlockPos pos, @Nullable Entity entity) {
        if (player == null || player instanceof FakePlayer) return null;
        ClaimService s = service(level);
        if (s == null) return null;
        String dim = Loader.id(level.dimension());
        if (!s.data().anyIn(dim)) return null;
        BlockPos at;
        Rights.Action action;
        if (entity != null) {
            if (entity instanceof Player || entity instanceof Enemy) return null;
            if (entity instanceof OwnableEntity own && player.getUUID().equals(own.getOwnerUUID())) return null;
            at = entity.blockPosition();
            action = Rights.Action.ENTITY;
        } else if (pos != null) {
            BlockState state = level.getBlockState(pos);
            if (state.is(FREE)) return null;
            at = pos;
            action = state.is(USE) ? Rights.Action.USE : Rights.Action.OPEN;
        } else {
            return null;
        }
        if (allowed(player, level, at, action)) return null;
        BlockPos world = SableLand.toWorld(level, at);
        UUID owner = s.data().owner(dim, Chunks.pack(world.getX() >> 4, world.getZ() >> 4));
        return owner == null ? null : ownerName(s, player.getUUID(), owner);
    }

    /** То же, что {@link #allowed}, но отказ уходит в журнал и игроку (для перехватов {@code mixin/}). */
    public static boolean check(@Nullable Player player, Level level, BlockPos pos, Rights.Action action) {
        if (allowed(player, level, pos, action)) return true;
        deny(player, level, pos, action);
        return false;
    }

    // ---- блоки ----

    private static void onBreak(BlockEvent.BreakEvent e) {
        if (!(e.getLevel() instanceof Level level)) return;
        if (Graves.own(e.getPlayer(), level, e.getPos())) {
            graveTaken(e.getPlayer(), level, e.getPos());
            return;
        }
        if (!check(e.getPlayer(), level, e.getPos(), Rights.Action.BUILD)) e.setCanceled(true);
    }

    /** Своя могила на земле, где строить нельзя: ломать можно, хозяевам земли строка в журнале. */
    private static void graveTaken(Player player, Level level, BlockPos pos) {
        if (allowed(player, level, pos, Rights.Action.BUILD)) return;
        ClaimService s = service(level);
        DenyLog log = ClaimsServer.log();
        if (s == null || log == null) return;
        String dim = Loader.id(level.dimension());
        BlockPos world = SableLand.toWorld(level, pos);
        UUID owner = s.data().owner(dim, Chunks.pack(world.getX() >> 4, world.getZ() >> 4));
        if (owner != null) log.add(owner, player.getUUID(), player.getGameProfile().getName(), false, ClaimService.Reason.GRAVE, dim, world.getX(), world.getY(), world.getZ());
    }

    private static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (!(e.getLevel() instanceof Level level)) return;
        if (!(e.getEntity() instanceof Player p)) {
            // эндермен ставит блок: как порча блоков мобом
            if (e.getEntity() instanceof Enemy && !mobMayGrief(e.getEntity(), level, e.getPos())) e.setCanceled(true);
            return;
        }
        if (e instanceof BlockEvent.EntityMultiPlaceEvent multi) {
            for (var snap : multi.getReplacedBlockSnapshots()) {
                if (!check(p, level, snap.getPos(), Rights.Action.BUILD)) {
                    e.setCanceled(true);
                    return;
                }
            }
            return;
        }
        if (!check(p, level, e.getPos(), Rights.Action.BUILD)) e.setCanceled(true);
    }

    private static void onLeftClick(PlayerInteractEvent.LeftClickBlock e) {
        if (Graves.own(e.getEntity(), e.getLevel(), e.getPos())) return;
        if (!check(e.getEntity(), e.getLevel(), e.getPos(), Rights.Action.BUILD)) e.setCanceled(true);
    }

    /** Правый клик по блоку: по умолчанию «Открывать»; тег {@code use} это «Двери»; тег {@code free} всегда; предмет-блок ещё «Строить». */
    private static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        Player p = e.getEntity();
        Level level = e.getLevel();
        BlockPos pos = e.getPos();
        BlockState state = level.getBlockState(pos);
        if (!state.is(FREE)) {
            Rights.Action a = state.is(USE) ? Rights.Action.USE : Rights.Action.OPEN;
            // с едой, луком, щитом в руке игрок, скорее всего, применяет предмет, а не блок: блок гасится молча, предмет
            // применяется отдельным пакетом (перепроверка 18.11, пункт 5)
            boolean quiet = usesInAir(p.getMainHandItem()) || usesInAir(p.getOffhandItem());
            if (quiet ? !allowed(p, level, pos, a) : !check(p, level, pos, a)) {
                // предмет в руке тоже не применяется: и блок, и предмет гасятся
                e.setCanceled(true);
                return;
            }
        }
        ItemStack stack = e.getItemStack();
        if (buildsWith(stack)) {
            BlockPos next = pos.relative(e.getFace() == null ? e.getHitVec().getDirection() : e.getFace());
            if (!check(p, level, pos, Rights.Action.BUILD) || !check(p, level, next, Rights.Action.BUILD)) {
                e.setUseItem(TriState.FALSE);
                if (state.is(FREE)) return;
                e.setCanceled(true);
            }
        }
    }

    private static boolean buildsWith(ItemStack stack) {
        return !stack.isEmpty() && (stack.getItem() instanceof BlockItem || stack.getItem() instanceof BucketItem || stack.is(BUILD_ITEMS));
    }

    /**
     * Предмет, который применяется в воздух: еда, питьё, лук, арбалет, щит, трезубец, подзорная труба, рог, кисть (у них
     * есть анимация применения), бросаемое (снежок, яйцо, зелье, жемчуг), удочка. Ставящие блоки не в счёт.
     */
    public static boolean usesInAir(ItemStack stack) {
        if (stack.isEmpty() || buildsWith(stack)) return false;
        net.minecraft.world.item.Item item = stack.getItem();
        return stack.getUseAnimation() != net.minecraft.world.item.UseAnim.NONE || item instanceof net.minecraft.world.item.ProjectileItem
            || item instanceof net.minecraft.world.item.EnderpearlItem || item instanceof net.minecraft.world.item.FishingRodItem;
    }

    /** Ведро, лодка и прочее, что ставится из {@code use}: событие не знает цели, повторяем луч и проверяем обе позиции. */
    private static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        ItemStack stack = e.getItemStack();
        if (!(stack.getItem() instanceof BucketItem) && !stack.is(BUILD_ITEMS)) return;
        Player p = e.getEntity();
        HitResult hit = p.pick(p.blockInteractionRange(), 0, true);
        if (!(hit instanceof BlockHitResult bh) || hit.getType() != HitResult.Type.BLOCK) return;
        BlockPos pos = bh.getBlockPos();
        if (!check(p, e.getLevel(), pos, Rights.Action.BUILD) || !check(p, e.getLevel(), pos.relative(bh.getDirection()), Rights.Action.BUILD)) {
            e.setCanceled(true);
        }
    }

    private static void onTool(BlockEvent.BlockToolModificationEvent e) {
        if (e.isSimulated() || !(e.getLevel() instanceof Level level)) return;
        if (!check(e.getPlayer(), level, e.getPos(), Rights.Action.BUILD)) e.setCanceled(true);
    }

    private static void onTrample(BlockEvent.FarmlandTrampleEvent e) {
        if (!(e.getLevel() instanceof Level level)) return;
        if (e.getEntity() instanceof Player p) {
            if (!check(p, level, e.getPos(), Rights.Action.BUILD)) e.setCanceled(true);
        } else if (!mobMayGrief(e.getEntity(), level, e.getPos())) {
            e.setCanceled(true);
        }
    }

    // ---- сущности ----

    /** Сущность защищена правом «Животные, рамки, стойки», кроме монстров и мобов, которые целятся в этого игрока. */
    static boolean entityAllowed(Player player, Entity target) {
        if (target instanceof Player) return true;
        if (target instanceof Enemy) return true;
        if (target instanceof Mob mob && mob.getTarget() == player) return true;
        // свой питомец: можно всегда
        if (target instanceof OwnableEntity own && player.getUUID().equals(own.getOwnerUUID())) return true;
        return check(player, target.level(), target.blockPosition(), Rights.Action.ENTITY);
    }

    private static void onDamage(LivingIncomingDamageEvent e) {
        LivingEntity victim = e.getEntity();
        Entity src = e.getSource().getEntity();
        if (!(src instanceof Player attacker)) return;
        ClaimService s = service(victim.level());
        if (s == null) return;
        String dim = Loader.id(victim.level().dimension());
        if (!s.data().anyIn(dim)) return;
        if (victim instanceof Player) {
            if (attacker != victim && !pvpAllowed(s, dim, attacker, victim)) {
                e.setCanceled(true);
                if (attacker instanceof ServerPlayer sp && !(attacker instanceof FakePlayer)) feedback(s, sp, ClaimService.Reason.PVP, null);
            }
            return;
        }
        if (!entityAllowed(attacker, victim)) e.setCanceled(true);
    }

    /** Бой игроков на земле: настройка сервера; «решает команда» берёт переключатель земли под жертвой и под нападающим. */
    static boolean pvpAllowed(ClaimService s, String dim, Entity attacker, Entity victim) {
        Settings.PvpMode mode = s.settings().pvpMode;
        if (mode == Settings.PvpMode.ALWAYS) return true;
        for (Entity e : new Entity[] {attacker, victim}) {
            UUID owner = s.data().owner(dim, Chunks.pack(e.getBlockX() >> 4, e.getBlockZ() >> 4));
            if (owner == null) continue;
            if (mode == Settings.PvpMode.NEVER) return false;
            if (!s.flag(owner, TeamLand.Flag.PVP)) return false;
        }
        return true;
    }

    /** Чанк, где появился снаряд без хозяина (раздатчик): по нему судится попадание (перепроверка 18.11, пункт 4). */
    private static final String SPAWN = "rysclaims:spawn";

    /** Измерение, где появился заряд ТНТ: через портал он приходит с пометкой чужого мира. */
    private static final String SPAWN_DIM = "rysclaims:spawn_dim";

    private static void onJoinLevel(net.neoforged.neoforge.event.entity.EntityJoinLevelEvent e) {
        if (e.loadedFromDisk() || e.getLevel().isClientSide) return;
        if (charge(e.getEntity())) markCharge(e.getEntity(), e.getLevel());
        if (!(e.getEntity() instanceof Projectile proj)) return;
        if (proj.getOwner() != null || proj.getPersistentData().contains(SPAWN)) return;
        proj.getPersistentData().putLong(SPAWN, Chunks.pack(proj.getBlockX() >> 4, proj.getBlockZ() >> 4));
    }

    /** Заряд, который едет или летит до взрыва: зажжённый ТНТ и вагонетка с ТНТ. */
    private static boolean charge(@Nullable Entity e) {
        return e instanceof net.minecraft.world.entity.item.PrimedTnt || e instanceof net.minecraft.world.entity.vehicle.MinecartTNT;
    }

    /** Помечает заряд чанком появления (с хозяином тоже: хозяин зажжённого ТНТ перезапуск не переживает). */
    private static void markCharge(Entity e, Level level) {
        net.minecraft.nbt.CompoundTag tag = e.getPersistentData();
        if (tag.contains(SPAWN)) return;
        BlockPos w = SableLand.toWorld(level, e.blockPosition());
        tag.putLong(SPAWN, Chunks.pack(w.getX() >> 4, w.getZ() >> 4));
        tag.putString(SPAWN_DIM, Loader.id(level.dimension()));
    }

    /**
     * Чанк появления заряда {@code e}; для прочих взрывов и заряда без пометки (появился до 0.2.17) чанк центра. Заряд из
     * другого измерения: {@code Long.MIN_VALUE}, такой земли ни у кого нет.
     */
    private static long chargeFrom(@Nullable Entity e, String dim, long center) {
        if (!charge(e) || !e.getPersistentData().contains(SPAWN)) return center;
        return dim.equals(e.getPersistentData().getString(SPAWN_DIM)) ? e.getPersistentData().getLong(SPAWN) : Long.MIN_VALUE;
    }

    /**
     * Снаряд без хозяина (стрела, огненный заряд, зелье из раздатчика) по блоку или сущности на земле другой команды, чем
     * чанк его появления: попадания нет, снаряд пропадает. Огненный заряд ставит огонь в {@code onHitBlock} без события,
     * стрела ломает рамки и картины. Настройка воронок и раздатчиков через границу снимает запрет. Снаряд без пометки
     * (появился до 0.0.29) не судится.
     */
    private static boolean ownerlessMay(Projectile proj, HitResult hit) {
        if (!proj.getPersistentData().contains(SPAWN)) return true;
        ClaimService s = service(proj.level());
        if (s == null) return true;
        String dim = Loader.id(proj.level().dimension());
        if (!s.data().anyIn(dim)) return true;
        BlockPos at = hit instanceof BlockHitResult bh ? bh.getBlockPos() : hit instanceof EntityHitResult eh ? eh.getEntity().blockPosition() : null;
        if (at == null) return true;
        if (hit instanceof EntityHitResult eh && (eh.getEntity() instanceof Player || eh.getEntity() instanceof Enemy)) return true;
        BlockPos w = SableLand.toWorld(proj.level(), at);
        return s.mayCross(dim, proj.getPersistentData().getLong(SPAWN), Chunks.pack(w.getX() >> 4, w.getZ() >> 4), s.settings().hoppersCross);
    }

    private static void onProjectile(ProjectileImpactEvent e) {
        Projectile proj = e.getProjectile();
        if (proj.getOwner() == null) {
            if (!proj.level().isClientSide && !ownerlessMay(proj, e.getRayTraceResult())) {
                e.setCanceled(true);
                proj.discard();
            }
            return;
        }
        if (!(proj.getOwner() instanceof Player owner)) return;
        if (e.getRayTraceResult() instanceof EntityHitResult hit) {
            Entity target = hit.getEntity();
            if (target instanceof Player victim) {
                ClaimService s = service(proj.level());
                if (s != null && victim != owner && !pvpAllowed(s, Loader.id(proj.level().dimension()), owner, victim)) e.setCanceled(true);
                return;
            }
            if (!entityAllowed(owner, target)) e.setCanceled(true);
        }
    }

    // ---- взрывы ----

    /**
     * Блоки и сущности взрыва остаются в списке, только если это можно: хозяин игрок судится его правом; хозяин моб
     * переключателем «Мобы портят блоки»; без хозяина можно, только если центр на земле той же команды и включён «Свои
     * взрывы ломают блоки»; ТНТ и вагонетка с ТНТ ещё и появиться должны на той же земле (ТНТ-пушка за границей, скептик
     * 25.12). Свободная земля открыта.
     */
    private static void onDetonate(ExplosionEvent.Detonate e) {
        Level level = e.getLevel();
        ClaimService s = service(level);
        if (s == null) return;
        String dim = Loader.id(level.dimension());
        if (!s.data().anyIn(dim)) return;
        Explosion ex = e.getExplosion();
        LivingEntity indirect = ex.getIndirectSourceEntity();
        Entity direct = ex.getDirectSourceEntity();
        Player player = indirect instanceof Player p ? p : null;
        boolean mob = player == null && (indirect instanceof Mob || direct instanceof Mob);
        BlockPos cpos = SableLand.toWorld(level, BlockPos.containing(ex.center()));
        long center = Chunks.pack(cpos.getX() >> 4, cpos.getZ() >> 4);
        long from = player instanceof FakePlayer ? Machines.tickingChunk(level) : Long.MIN_VALUE;
        long spawn = chargeFrom(direct, dim, center);
        Map<Long, Boolean> byChunk = new HashMap<>();
        Map<UUID, BlockPos> saved = new HashMap<>();
        Iterator<BlockPos> it = e.getAffectedBlocks().iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            BlockPos w = SableLand.toWorld(level, pos);
            long chunk = Chunks.pack(w.getX() >> 4, w.getZ() >> 4);
            boolean ok = byChunk.computeIfAbsent(chunk, ch -> explosionMay(s, dim, ch, player, mob, center, spawn, from, Rights.Action.BUILD));
            if (!ok) {
                it.remove();
                UUID owner = s.data().owner(dim, chunk);
                if (owner != null) saved.putIfAbsent(owner, w);
            }
        }
        // журнал хозяев: «Взрыв крипера не тронул блоки» (план, макет 43)
        DenyLog log = ClaimsServer.log();
        if (log != null && !saved.isEmpty()) {
            String name = player != null ? player.getGameProfile().getName()
                : direct != null ? net.minecraft.world.entity.EntityType.getKey(direct.getType()).toString()
                : indirect != null ? net.minecraft.world.entity.EntityType.getKey(indirect.getType()).toString() : "";
            UUID actor = player == null ? null : player.getUUID();
            saved.forEach((owner, w) -> log.add(owner, actor, name, false, ClaimService.Reason.EXPLOSION, dim, w.getX(), w.getY(), w.getZ()));
        }
        Map<Long, Boolean> byChunkEntity = new HashMap<>();
        Iterator<Entity> ents = e.getAffectedEntities().iterator();
        while (ents.hasNext()) {
            Entity target = ents.next();
            if (target instanceof Player || target instanceof Enemy) continue;
            long chunk = Chunks.pack(target.getBlockX() >> 4, target.getBlockZ() >> 4);
            boolean ok = byChunkEntity.computeIfAbsent(chunk, ch -> explosionMay(s, dim, ch, player, mob, center, spawn, from, Rights.Action.ENTITY));
            if (!ok) ents.remove();
        }
    }

    private static boolean explosionMay(ClaimService s, String dim, long chunk, @Nullable Player player, boolean mob, long center,
                                        long spawn, long from, Rights.Action action) {
        UUID owner = s.data().owner(dim, chunk);
        if (owner == null || !s.settings().protection) return true;
        TeamLand land = s.data().land(owner);
        if (player != null) {
            if (player instanceof FakePlayer fake) return machine(s, fake, dim, from, chunk, action);
            return s.can(player.getUUID(), dim, chunk, action);
        }
        if (mob) return s.flag(owner, TeamLand.Flag.MOB_GRIEF);
        return s.ownerlessExplosion(dim, spawn, center, chunk);
    }

    // ---- мобы ----

    /** Порчу блоков мобами судит земля; без земли решает игра. Мирные мобы (овцы, жители, големы) не трогаются. */
    public static boolean mobMayGrief(@Nullable Entity entity, Level level, BlockPos pos) {
        if (entity == null || entity instanceof Player) return true;
        ClaimService s = service(level);
        if (s == null) return true;
        String dim = Loader.id(level.dimension());
        if (!s.data().anyIn(dim) || !s.settings().protection) return true;
        BlockPos w = SableLand.toWorld(level, pos);
        UUID owner = s.data().owner(dim, Chunks.pack(w.getX() >> 4, w.getZ() >> 4));
        if (owner == null) return true;
        return s.flag(owner, TeamLand.Flag.MOB_GRIEF);
    }

    private static void onMobGrief(EntityMobGriefingEvent e) {
        Entity entity = e.getEntity();
        if (!(entity instanceof Enemy) || !e.canGrief()) return;
        if (!mobMayGrief(entity, entity.level(), entity.blockPosition())) e.setCanGrief(false);
    }

    // ---- поршни ----

    /** Поршень: ни один двигаемый или ломаемый блок не уходит с земли другой команды и не приходит на неё. */
    private static void onPiston(PistonEvent.Pre e) {
        if (!(e.getLevel() instanceof Level level)) return;
        ClaimService s = service(level);
        if (s == null) return;
        String dim = Loader.id(level.dimension());
        if (!s.data().anyIn(dim) || s.settings().pistonsCross || !s.settings().protection) return;
        BlockPos piston = e.getPos();
        UUID pistonOwner = s.data().owner(dim, Chunks.pack(piston.getX() >> 4, piston.getZ() >> 4));
        if (!nearOtherLand(s, dim, piston, pistonOwner)) return;
        PistonStructureResolver r = e.getStructureHelper();
        if (r == null || !r.resolve()) return;
        var dir = r.getPushDirection();
        for (BlockPos pos : r.getToPush()) {
            if (foreign(s, dim, pos, pistonOwner) || foreign(s, dim, pos.relative(dir), pistonOwner)) {
                e.setCanceled(true);
                return;
            }
        }
        for (BlockPos pos : r.getToDestroy()) {
            if (foreign(s, dim, pos, pistonOwner)) {
                e.setCanceled(true);
                return;
            }
        }
    }

    /** Поршень дотягивается не дальше 13 блоков: смотрим, есть ли рядом земля другой команды. */
    private static boolean nearOtherLand(ClaimService s, String dim, BlockPos pos, @Nullable UUID owner) {
        int cx0 = (pos.getX() - 13) >> 4, cx1 = (pos.getX() + 13) >> 4, cz0 = (pos.getZ() - 13) >> 4, cz1 = (pos.getZ() + 13) >> 4;
        for (int x = cx0; x <= cx1; x++) {
            for (int z = cz0; z <= cz1; z++) {
                UUID o = s.data().owner(dim, Chunks.pack(x, z));
                if (o != null && !o.equals(owner)) return true;
            }
        }
        return false;
    }

    private static boolean foreign(ClaimService s, String dim, BlockPos pos, @Nullable UUID pistonOwner) {
        UUID o = s.data().owner(dim, Chunks.pack(pos.getX() >> 4, pos.getZ() >> 4));
        return o != null && !o.equals(pistonOwner);
    }

    // ---- жидкость ставит блок ----

    /**
     * Лава поджигает соседний блок, вода и лава дают камень и обсидиан ({@code FluidPlaceBlockEvent}): на землю другой
     * команды, чем жидкость, только с настройкой сервера (огонь по настройке огня). Событие не отменяется, поэтому блок
     * остаётся прежним.
     */
    private static void onFluidPlace(BlockEvent.FluidPlaceBlockEvent e) {
        BlockPos pos = e.getPos(), from = e.getLiquidPos();
        if (((pos.getX() ^ from.getX()) >> 4) == 0 && ((pos.getZ() ^ from.getZ()) >> 4) == 0) return;
        if (!(e.getLevel() instanceof Level level)) return;
        boolean fire = e.getNewState().getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock;
        boolean ok = fire ? Borders.fire(level, from, pos) : Borders.fluid(level, from, pos);
        if (!ok) e.setNewState(e.getOriginalState());
    }

    public static void clear() {
        LAST_DENY.clear();
    }
}
