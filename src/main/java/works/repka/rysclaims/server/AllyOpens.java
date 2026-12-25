package works.repka.rysclaims.server;

import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import works.repka.ryscore.team.TeamsApi;
import works.repka.rysclaims.data.Rights;

/**
 * «Что открывает союз» для окна команд (25.12): по каждой команде четыре да или нет (сундуки, двери, стройка, животные) из
 * настоящих прав земли. Ответ лежит в данных команды через контракт ядра ({@code TeamsApi.putData}), RYSTeams показывает
 * его значками у союзников и у предложений союза. Без RYSTeams команд нет, и писать некому.
 */
final class AllyOpens {
    /** Ключ и поля читает RYSTeams 0.2.25: {@code build}, {@code open}, {@code use}, {@code entity}. */
    static final ResourceLocation KEY = ResourceLocation.fromNamespaceAndPath("rysteams", "ally_opens");

    private AllyOpens() {}

    /** Раз в секунду: сверка с тем, что уже лежит у команды. Так видна любая перемена: права, участок, настройка сервера. */
    static void tick(ClaimService s) {
        TeamsApi api = TeamsApi.get();
        for (UUID team : api.teams()) {
            CompoundTag now = tag(s.allyBits(team));
            if (!now.equals(api.getData(team, KEY))) api.putData(team, KEY, now);
        }
    }

    static CompoundTag tag(int bits) {
        CompoundTag x = new CompoundTag();
        for (Rights.Action a : Rights.Action.values()) x.putBoolean(a.key(), (bits & 1 << a.ordinal()) != 0);
        return x;
    }
}
