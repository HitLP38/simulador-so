package pe.uni.so.aleatorio;

/**
 * Ecuaciones del modelo de carga: peso del proceso, pedidos de E/S, duración del servicio y proceso con
 * error.
 * LAMBDA fija cuánto pesa el proceso frente al azar.
 * Requisito: P11, P12, E10, E11.
 */
public final class Ecuaciones {
    public static final double LAMBDA = 0.6;

    private Ecuaciones() {}

    /** Ecuación 2: peso del proceso en (0, 1], según su ráfaga y su tamaño. */
    public static double peso(int burst, int burstMax, long tamano, long tamanoMax) {
        return 0.5 * burst / burstMax + 0.5 * (double) tamano / tamanoMax;
    }

    /** Ecuación 3: cantidad de pedidos de E/S en [5, 10]; cada pedido genera 2 interrupciones. */
    public static int pedidosES(double w, Lcg rng) {
        return 5 + (int) Math.round(5 * (LAMBDA * w + (1 - LAMBDA) * rng.uniforme()));
    }

    /** Ecuación 4: duración de un servicio de E/S en [5, 20] unidades de tiempo. */
    public static int duracionES(double w, Lcg rng) {
        return 5 + (int) Math.round(15 * (LAMBDA * w + (1 - LAMBDA) * rng.uniforme()));
    }

    /** Ecuación 7: tamaño del bloque en el que falla exactamente un proceso (1/200 = 0,5 %). */
    public static final int BLOQUE_ERRORES = 200;

    /** Ecuación 7: posición, desde 0, del proceso con error del bloque k: 200k + ⌊200U⌋. */
    public static int posicionErrado(int k, double u) {
        return BLOQUE_ERRORES * k + (int) Math.floor(BLOQUE_ERRORES * u);
    }

    /** Ecuación 7: instrucción (1 a b − 1) en la que falla un proceso de ráfaga b. */
    public static int instanteFallo(int burst, double u) {
        return 1 + (int) Math.floor(u * Math.max(0, burst - 1));
    }
}
