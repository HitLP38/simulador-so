package pe.uni.so.procesos;

import pe.uni.so.interrupciones.TipoInterrupcion;

/**
 * Códigos de terminación por error, guardados en la PCB. E01–E03 provienen de excepciones de la CPU; E04, de
 * la señal de cancelación del teclado.
 * Requisito: P9.
 */
public enum CodigoError {
    E01(1, "Acceso ilegal a memoria", TipoInterrupcion.ACCESO_ILEGAL),
    E02(2, "División por cero", TipoInterrupcion.DIVISION_CERO),
    E03(3, "Instrucción inválida", TipoInterrupcion.INSTRUCCION_INVALIDA),
    E04(4, "Cancelado por el usuario", null);

    public final int numero;
    public final String descripcion;
    /** Excepción de la CPU que produce el código; null para E04. */
    public final TipoInterrupcion excepcion;

    CodigoError(int numero, String descripcion, TipoInterrupcion excepcion) {
        this.numero = numero;
        this.descripcion = descripcion;
        this.excepcion = excepcion;
    }

    /** Códigos que asigna el módulo de errores (E01–E03). */
    public static final java.util.List<CodigoError> DE_EXCEPCION = java.util.List.of(E01, E02, E03);

    /** Ecuación 7: código del proceso con error según U (un tercio cada uno). Requisito: P10. */
    public static CodigoError conU(double u) {
        return DE_EXCEPCION.get(Math.min(DE_EXCEPCION.size() - 1, (int) Math.floor(u * DE_EXCEPCION.size())));
    }

    /** Etiqueta descriptiva, por ejemplo «E01 · Acceso ilegal a memoria (0x0D)». */
    public String etiqueta() {
        return name() + " · " + descripcion + (excepcion == null ? "" : String.format(" (0x%02X)", excepcion.vector));
    }
}
