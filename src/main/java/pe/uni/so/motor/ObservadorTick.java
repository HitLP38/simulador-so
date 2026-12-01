package pe.uni.so.motor;

/**
 * Observador de ticks (patrón Observer): recibe una {@link Instantanea} al cerrar cada tick. Requisito: P16.
 */
@FunctionalInterface
public interface ObservadorTick {
    void alCerrarTick(Instantanea foto);
}
