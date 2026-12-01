package pe.uni.so.excepciones;

/** Parámetro de configuración fuera de su rango válido. */
public class ParametroInvalidoException extends SimuladorException {
    public ParametroInvalidoException(String mensaje) { super(mensaje); }
}
