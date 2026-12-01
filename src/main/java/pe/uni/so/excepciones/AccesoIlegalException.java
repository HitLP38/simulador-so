package pe.uni.so.excepciones;

/** Acceso fuera de los límites del proceso; el proceso termina con el código E01. Requisito: P9. */
public class AccesoIlegalException extends SimuladorException {
    public AccesoIlegalException(int pid, long direccion) {
        super("P" + pid + ": acceso ilegal a 0x" + Long.toHexString(direccion).toUpperCase());
    }
}
