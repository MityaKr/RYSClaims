package works.repka.rysclaims.data;

import org.jetbrains.annotations.Nullable;
import works.repka.ryscore.claims.ClaimsApi;

/** Имя земли сервера ({@link ClaimsApi#SERVER_LAND}): безымянную клиент подписывает «Земля сервера», названную оператором с именем. */
public final class ServerLand {
    /** Имя записи, которую завёл мод или {@code /claims admin server} без имени. */
    public static final String DEFAULT = "Server";

    private ServerLand() {}

    /** Дал ли оператор земле сервера своё имя ({@code /claims admin server Спавн}). */
    public static boolean named(@Nullable String name) {
        return name != null && !name.isBlank() && !DEFAULT.equals(name);
    }
}
