package works.repka.rysclaims.server;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import works.repka.ryscore.player.PlayerMoves;
import works.repka.rysclaims.RYSClaims;

/**
 * Перенос игрока на новый UUID (ядро 1.34, {@code /rys player move}): личная земля с участками и правами, личная добавка,
 * доступы на чужой земле, аренды, «кто занял» у чанков. Земля команды за командой и остаётся: её id при переносе не
 * меняется. Земля нового ничего не теряет: чанки складываются, поэтому конфликта здесь не бывает. Земля прежней команды
 * нового из него одного при замене переходит команде, с которой он переезжает ({@link ClaimService#inherit}).
 */
public final class ClaimMove implements PlayerMoves.Provider {
    @Override
    public String modId() {
        return RYSClaims.MODID;
    }

    @Override
    public Component name() {
        return Component.translatableWithFallback("rysclaims.move.name", "Land");
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public PlayerMoves.Findings preview(PlayerMoves.Context c) {
        ClaimService s = ClaimsServer.service();
        gone = c.replace() ? gone(s, c.from(), c.to()) : null;
        PlayerMoves.Findings out = PlayerMoves.Findings.nothing();
        lines(s, c.from()).forEach(out::andFound);
        if (gone != null) gone.lines().forEach(out::andFound);
        int own = s.data().claimed(c.to());
        if (own > 0) out.kept(chunks(own));
        return out;
    }

    /**
     * Своя команда нового из него одного: при замене мод команд убирает её в архив раньше земли (порядок 10), поэтому кому
     * достанется её земля, решается при показе. Ядро зовёт показ прямо перед переносом.
     */
    private record Gone(UUID from, UUID to, UUID team, UUID into, String name, List<Component> lines) {}

    private @Nullable Gone gone;

    private static @Nullable Gone gone(ClaimService s, UUID from, UUID to) {
        UUID team = s.teams().teamOf(to), into = s.teams().teamOf(from);
        // соло без команды: своя земля нового и так остаётся при нём
        if (team.equals(to) || into.equals(from) || team.equals(into) || s.teams().members(team).size() != 1) return null;
        String name = Commands.teamName(s, team).getString();
        ClaimService.Heritage h = s.heritage(team, into, from, to);
        List<Component> out = new ArrayList<>();
        if (h.claims() > 0) out.add(Component.translatableWithFallback("rysclaims.move.gone", "from team %s: chunks %s, force loaded %s", name, h.claims(), h.forced()));
        if (h.freed() > 0) out.add(Component.translatableWithFallback("rysclaims.move.gone_freed", "over the limit, will be released within a week: %s", h.freed()));
        if (h.unforced() > 0) out.add(trimmed(h.unforced()));
        if (h.returned() > 0) out.add(Component.translatableWithFallback("rysclaims.move.gone_returned", "rented chunks go back to their owners: %s", h.returned()));
        return new Gone(from, to, team, into, name, out);
    }

    /** Что записано за старым UUID. */
    private static List<Component> lines(ClaimService s, UUID from) {
        ClaimService.Traces t = s.traces(from);
        List<Component> out = new ArrayList<>();
        if (t.claims() > 0) out.add(chunks(t.claims()));
        if (t.forced() > 0) out.add(Component.translatableWithFallback("rysclaims.move.forced", "force loaded: %s", t.forced()));
        if (t.bonusClaims() != 0 || t.bonusForce() != 0) {
            out.add(Component.translatableWithFallback("rysclaims.move.bonus", "limit bonus: %s and %s", t.bonusClaims(), t.bonusForce()));
        }
        if (t.trusted() > 0) out.add(Component.translatableWithFallback("rysclaims.move.trusted", "trusted on others' land: %s", t.trusted()));
        if (t.leases() > 0) out.add(Component.translatableWithFallback("rysclaims.move.leases", "leases: %s", t.leases()));
        if (t.authored() > 0) out.add(Component.translatableWithFallback("rysclaims.move.authored", "claimed for a team: %s", t.authored()));
        if (t.records() > 0) out.add(Component.translatableWithFallback("rysclaims.move.records", "former teams: %s", t.records()));
        return out;
    }

    @Override
    public PlayerMoves.Report move(PlayerMoves.Context c) {
        ClaimService s = ClaimsServer.service();
        PlayerMoves.Report out = PlayerMoves.Report.create();
        lines(s, c.from()).forEach(out::line);
        Gone g = gone;
        gone = null;
        int off = s.movePlayer(c.from(), c.to());
        Membership.moved(c.from(), c.to());
        DenyLog log = ClaimsServer.log();
        if (log != null) log.move(c.from(), c.to());
        if (off > 0) out.line(trimmed(off));
        // новый уже в чужой команде, значит прежняя ушла в архив; не ушла (сбой у мода команд), и земля остаётся ей
        if (g != null && g.from().equals(c.from()) && g.to().equals(c.to()) && s.teams().teamOf(c.to()).equals(g.into())) {
            s.inherit(g.team(), g.into(), c.to(), g.name());
            g.lines().forEach(out::line);
        }
        return out;
    }

    private static Component trimmed(int n) {
        return Component.translatableWithFallback("rysclaims.move.trimmed", "force loading over the limit turned off: %s", n);
    }

    @Override
    public List<String> files(PlayerMoves.Context c) {
        return List.of("rysclaims/log/" + c.from() + ".jsonl", "rysclaims/log/" + c.to() + ".jsonl");
    }

    private static Component chunks(int n) {
        return Component.translatableWithFallback("rysclaims.move.chunks", "chunks: %s", n);
    }
}
