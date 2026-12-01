package pe.uni.so.excepciones;

/** No hay marcos libres suficientes para admitir el proceso. Requisito: I6. */
public class MemoriaInsuficienteException extends SimuladorException {
    public MemoriaInsuficienteException(int pedidos, int libres) {
        super("Se piden " + pedidos + " marcos y solo hay " + libres + " libres");
    }
}
