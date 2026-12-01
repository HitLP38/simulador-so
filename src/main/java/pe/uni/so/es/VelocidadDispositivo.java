package pe.uni.so.es;

import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Velocidad de un dispositivo: escala la duración de cada pedido de E/S. Un dispositivo lento tarda el doble
 * y uno rápido la mitad, redondeando hacia arriba y con un mínimo de 1 tick.
 * Requisito: G5.
 */
public enum VelocidadDispositivo {
    LENTO("Lento", 2.0),
    NORMAL("Normal", 1.0),
    RAPIDO("Rápido", 0.5);

    public final String etiqueta;
    public final double factor;

    VelocidadDispositivo(String etiqueta, double factor) {
        this.etiqueta = etiqueta;
        this.factor = factor;
    }

    /** Duración en ticks de un pedido que a velocidad normal tarda {@code duracion} ticks. */
    public int ajustar(int duracion) {
        if (duracion < 1) throw new ParametroInvalidoException("La duración de una E/S debe ser ≥ 1 tick (" + duracion + ")");
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1, Math.ceil(duracion * factor)));
    }

    @Override public String toString() { return etiqueta; }
}
