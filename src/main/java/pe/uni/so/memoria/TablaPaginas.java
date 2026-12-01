package pe.uni.so.memoria;

import java.util.Map;
import java.util.TreeMap;
import pe.uni.so.excepciones.EventoInvalidoException;

/**
 * Tabla de páginas de un proceso: página → marco, con bits de validez, referencia y modificación. Una página
 * ausente o inválida produce un fallo de página.
 * Requisito: M1, M4.
 */
public class TablaPaginas {

    /** Entrada de la tabla: marco y bits de control. */
    public static final class Entrada {
        private int marco;
        private boolean valida, referenciada, modificada;

        public int marco() { return marco; }
        public boolean valida() { return valida; }
        public boolean referenciada() { return referenciada; }
        public boolean modificada() { return modificada; }
        void marcarUso(boolean escritura) { referenciada = true; if (escritura) modificada = true; }
    }

    private final Map<Long, Entrada> entradas = new TreeMap<>();

    /** Carga la página en el marco indicado y la marca válida. */
    public void cargar(long pagina, int marco) {
        if (marco < 0) throw new EventoInvalidoException("Marco negativo: " + marco);
        Entrada e = entradas.computeIfAbsent(pagina, p -> new Entrada());
        e.marco = marco;
        e.valida = true;
        e.referenciada = false;
        e.modificada = false;
    }

    /** Registra la página en el espacio virtual sin marco (inválida). Requisito: M1. */
    public void registrar(long pagina) {
        if (pagina < 0) throw new EventoInvalidoException("Página negativa: " + pagina);
        entradas.putIfAbsent(pagina, new Entrada());
    }

    /** Carga páginas consecutivas en marcos consecutivos. Requisito: M3. */
    public void cargarContiguo(long primeraPagina, int paginas, int primerMarco) {
        if (primeraPagina < 0 || paginas < 0 || primerMarco < 0 || (long) primerMarco + paginas - 1 > Integer.MAX_VALUE
                || (paginas > 0 && primeraPagina > Long.MAX_VALUE - (paginas - 1L)))       // evita desbordar long en la última página
            throw new EventoInvalidoException("Rango inválido: " + paginas + " páginas desde la " + primeraPagina
                    + " en marcos desde el " + primerMarco);
        for (int i = 0; i < paginas; i++) cargar(primeraPagina + i, primerMarco + i);
    }

    /** Saca la página de memoria y la marca inválida. */
    public void invalidar(long pagina) {
        Entrada e = entradas.get(pagina);
        if (e != null) e.valida = false;
    }

    /** Entrada de la página, o null si nunca se cargó. */
    public Entrada entrada(long pagina) { return entradas.get(pagina); }

    /** Entradas en orden de página, solo lectura. */
    public Map<Long, Entrada> entradas() { return java.util.Collections.unmodifiableMap(entradas); }

    public int paginasValidas() { return (int) entradas.values().stream().filter(Entrada::valida).count(); }
}
