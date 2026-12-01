package pe.uni.so.excepciones;

/** Fallo de página (0x0E): la página pertenece al proceso pero no está en un marco. Requisito: M1. */
public class FalloPaginaException extends SimuladorException {
    public final int pid;
    public final long pagina;

    public FalloPaginaException(int pid, long pagina) {
        super("P" + pid + ": fallo de página en la página " + pagina + " (no está en memoria)");
        this.pid = pid;
        this.pagina = pagina;
    }
}
