package works.repka.rysclaims.compat.sable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import works.repka.rysclaims.RYSClaims;
import works.repka.rysclaims.data.Chunks;
import works.repka.rysclaims.data.Rights;
import works.repka.rysclaims.server.ClaimService;
import works.repka.rysclaims.server.ClaimsServer;
import works.repka.rysclaims.server.Loader;

/**
 * Сборка постройки Sable: что из блоков можно забрать и чей у постройки дом. Зовётся из {@code SableGatherMixin} и
 * {@code SableAssemblyMixin}.
 */
public final class SableAssembly {
    private SableAssembly() {}

    /** Чья сборка: команда-дом и игрок у рычага. {@code blocks} это набор сборщика, по нему {@link #start} узнаёт свою сборку. */
    public record Site(@Nullable UUID home, @Nullable UUID actor, @Nullable Iterable<BlockPos> blocks) {}

    /** Сборка, которую начал сборщик или поворотный подшипник, до вызова {@code assembleBlocks}. */
    private static final ThreadLocal<Site> PENDING = new ThreadLocal<>();

    /**
     * Сборщик или подшипник в {@code self} нашёл блоки постройки. Дом это земля самого {@code self}: якорь, который потом
     * получит Sable, это случайный блок набора, он бывает и на чужой земле. Чужое из набора выкидывается на месте, тогда
     * и якорь выбирается из своего.
     */
    public static Collection<BlockPos> gathered(Level level, BlockPos self, Collection<BlockPos> blocks) {
        PENDING.remove();
        if (!(level instanceof ServerLevel sl) || !ClaimsServer.running()) return blocks;
        Site site = site(sl, self, blocks);
        int before = blocks.size();
        blocks.retainAll(new HashSet<>(filter(sl, site, blocks)));
        dropped(self, before - blocks.size());
        if (!blocks.isEmpty()) PENDING.set(site);
        return blocks;
    }

    /** Начало {@code assembleBlocks}: сборка из {@link #gathered} или чужая (команда оператора, раскол постройки), тогда по якорю. */
    public static @Nullable Site start(ServerLevel level, BlockPos anchor, Iterable<BlockPos> blocks) {
        Site p = PENDING.get();
        PENDING.remove();
        if (!ClaimsServer.running()) return null;
        return p != null && p.blocks() == blocks ? p : site(level, anchor, null);
    }

    /** Блоки сборки без чужих. Отдаётся новый список: исходный может быть одноразовым. */
    public static Iterable<BlockPos> filter(ServerLevel level, BlockPos anchor, @Nullable Site site, Iterable<BlockPos> blocks) {
        if (site == null || blocks == null) return blocks;
        List<BlockPos> all = new ArrayList<>();
        for (BlockPos p : blocks) all.add(p.immutable());
        List<BlockPos> kept = filter(level, site, all);
        dropped(anchor, all.size() - kept.size());
        return kept;
    }

    /** После сборки: дом подуровня. На ничьей земле это команда игрока сборщика, если он известен, иначе дома нет. */
    public static void assembled(@Nullable Site site, @Nullable Object subLevel) {
        if (site == null || subLevel == null || !ClaimsServer.running()) return;
        UUID id = SableLand.id(subLevel);
        if (id == null) return;
        ClaimsServer.service().data().home(id, site.home());
        ClaimsServer.markDirty();
    }

    /** Что из блоков можно забрать: ничьё, дома и там, где игроку у рычага можно строить (режим оператора тоже). */
    public static List<BlockPos> keep(Iterable<BlockPos> blocks, @Nullable UUID home, Function<BlockPos, UUID> owner, Predicate<BlockPos> allowed) {
        List<BlockPos> kept = new ArrayList<>();
        for (BlockPos p : blocks) {
            UUID o = owner.apply(p);
            if (o == null || o.equals(home) || allowed.test(p)) kept.add(p.immutable());
        }
        return kept;
    }

    private static List<BlockPos> filter(ServerLevel level, Site site, Collection<BlockPos> blocks) {
        ClaimService s = ClaimsServer.service();
        String dim = Loader.id(level.dimension());
        if (!s.data().anyIn(dim) || !s.settings().protection) return List.copyOf(blocks);
        UUID actor = site.actor();
        return keep(blocks, site.home(),
            p -> plot(p) ? null : s.data().owner(dim, chunk(p)),
            p -> actor != null && s.can(actor, dim, chunk(p), Rights.Action.BUILD));
    }

    /** Блок в участке Sable это уже часть постройки: его не судим, а отделённая часть наследует дом постройки. */
    private static Site site(ServerLevel level, BlockPos at, @Nullable Iterable<BlockPos> blocks) {
        ClaimService s = ClaimsServer.service();
        Player player = SableDisassembly.actor();
        UUID actor = player == null ? null : player.getUUID();
        UUID home = plot(at) ? SableLand.home(level, at) : s.data().owner(Loader.id(level.dimension()), chunk(at));
        // ничья земля: дом это команда игрока, который дёрнул рычаг сборщика (иначе свою постройку не разобрать у себя)
        if (home == null && actor != null) home = s.teams().teamOf(actor);
        return new Site(home, actor, blocks);
    }

    private static void dropped(BlockPos at, int count) {
        if (count > 0) RYSClaims.LOG.info("RYSClaims: Sable contraption assembly by {} skipped {} blocks on foreign land", at.toShortString(), count);
    }

    private static boolean plot(BlockPos p) {
        return Chunks.sablePlot(p.getX() >> 4, p.getZ() >> 4);
    }

    private static long chunk(BlockPos p) {
        return Chunks.pack(p.getX() >> 4, p.getZ() >> 4);
    }
}
