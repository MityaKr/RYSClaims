package works.repka.rysclaims.compat.create;

/** Пушка схем Create или Applied Create (перехваты {@code mixin/compat}): блок-сущность, которая печатает схему выстрелами. */
public interface PrintingCannon {
    /**
     * Цель закрыта: пушка больше не ждёт предмет для неё и идёт к следующей. Без этого пушка, которая встала на нехватке
     * предмета, стояла бы вечно, если землю под целью тем временем заняли: Create не сдвигает печать, пока предмет не найден.
     */
    void rysclaims$skip();
}
