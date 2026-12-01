package pe.uni.so.motor;

/**
 * Los 5 momentos en que se invoca al planificador de corto plazo. En a y e el proceso deja la CPU; b, c y d
 * permiten la expropiación.
 * Requisito: P6.
 */
public enum Momento {
    A("el proceso en ejecución pide E/S y pasa a Bloqueado"),
    B("el proceso en ejecución vuelve a Listo (fin de quantum o expropiación)"),
    C("un proceso termina su E/S y pasa de Bloqueado a Listo"),
    D("un proceso nuevo es admitido y pasa a Listo"),
    E("el proceso en ejecución termina");

    public final String descripcion;

    Momento(String descripcion) { this.descripcion = descripcion; }

    /** Indica si el momento permite expropiar (b, c y d). */
    public boolean puedeExpropiar() { return this == B || this == C || this == D; }
}
