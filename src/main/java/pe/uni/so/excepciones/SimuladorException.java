package pe.uni.so.excepciones;

/** Excepción base de los errores propios del simulador. */
public class SimuladorException extends RuntimeException {
    public SimuladorException(String mensaje) { super(mensaje); }
}
