package pe.uni.so.excepciones;

/** Evento del simulador sin proceso al cual aplicarse (CPU libre o cola de dispositivo vacía). */
public class EventoInvalidoException extends SimuladorException {
    public EventoInvalidoException(String mensaje) { super(mensaje); }
}
