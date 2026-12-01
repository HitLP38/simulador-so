package pe.uni.so.memoria;

import java.util.EnumMap;
import java.util.Map;
import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Espacio lógico de un proceso: texto, datos (20–40 % del texto), heap (10–30 % del texto, tamaño máximo) y
 * pila (tamaño fijo). Cada segmento se divide en páginas del tamaño de marco y empieza en un límite de
 * página.
 * En el espacio de 32 bits, el texto empieza en 0x0000_0000, le siguen los datos y el heap, que crece hacia
 * arriba, y la pila ocupa el tope y crece hacia abajo. El hueco entre heap y pila no pertenece al proceso:
 * acceder a él es un acceso ilegal (E01).
 * Requisito: I1, I3, I5, M3.
 */
public final class EspacioProceso {

    public enum Segmento { TEXTO, DATOS, HEAP, PILA }

    /** Tope del espacio lógico de 32 bits. */
    public static final long LIMITE_VIRTUAL = 1L << 32;
    public static final long PILA_POR_DEFECTO = 64 * 1024;

    private final long bloque;
    private final Map<Segmento, Long> tamano = new EnumMap<>(Segmento.class);

    /**
     * @param texto tamaño del ejecutable en bytes
     * @param fraccionDatos proporción de datos respecto del texto, entre 0,20 y 0,40
     * @param fraccionHeap proporción máxima del heap respecto del texto, entre 0,10 y 0,30
     * @param pila tamaño fijo de la pila en bytes
     * @param bloque tamaño de página y de marco: potencia de 2 entre 32 KiB y 2 MiB
     */
    public EspacioProceso(long texto, double fraccionDatos, double fraccionHeap, long pila, long bloque) {
        MapaBits.validarBloque(bloque);                                 // lanza ParametroInvalidoException si no es potencia de 2
        if (texto <= 0) throw new ParametroInvalidoException("El ejecutable debe medir más de 0 bytes (" + texto + ")");
        if (pila <= 0) throw new ParametroInvalidoException("La pila debe medir más de 0 bytes (" + pila + ")");
        if (!(fraccionDatos >= 0.20 && fraccionDatos <= 0.40))          // la condición negada también rechaza NaN
            throw new ParametroInvalidoException("Datos debe ser 20–40 % del texto (" + fraccionDatos + ")");
        if (!(fraccionHeap >= 0.10 && fraccionHeap <= 0.30))
            throw new ParametroInvalidoException("Heap debe ser 10–30 % del texto (" + fraccionHeap + ")");
        if (texto >= LIMITE_VIRTUAL || pila >= LIMITE_VIRTUAL)
            throw new ParametroInvalidoException("Un segmento no puede medir 4 GiB o más");
        this.bloque = bloque;
        tamano.put(Segmento.TEXTO, texto);
        tamano.put(Segmento.DATOS, Math.round(fraccionDatos * texto));
        tamano.put(Segmento.HEAP, Math.round(fraccionHeap * texto));
        tamano.put(Segmento.PILA, pila);
        long reservado = 0;                                              // en long para evitar desbordamiento
        for (Segmento s : Segmento.values()) reservado += MapaBits.bloques(tamano(s), bloque) * bloque;
        if (reservado > LIMITE_VIRTUAL)
            throw new ParametroInvalidoException("El proceso no cabe en el espacio lógico de 32 bits");
    }

    public EspacioProceso(long texto, double fraccionDatos, double fraccionHeap, long bloque) {
        this(texto, fraccionDatos, fraccionHeap, PILA_POR_DEFECTO, bloque);
    }

    public long bloque() { return bloque; }
    public long tamano(Segmento s) { return tamano.get(s); }
    public long total() { return tamano.values().stream().mapToLong(Long::longValue).sum(); }

    /** Páginas del segmento: ⌈tamaño / B⌉. Requisito: I3. */
    public int paginas(Segmento s) { return Math.toIntExact(MapaBits.bloques(tamano(s), bloque)); }
    public int paginasTotales() { int n = 0; for (Segmento s : Segmento.values()) n += paginas(s); return n; }

    /** Fragmentación interna del segmento: espacio sin usar en su última página. Requisito: I5. */
    public long desperdicio(Segmento s) { return MapaBits.desperdicio(tamano(s), bloque); }
    public long desperdicioTotal() { long d = 0; for (Segmento s : Segmento.values()) d += desperdicio(s); return d; }

    /** Desperdicio como porcentaje de los bytes reservados en páginas. Requisito: I5. */
    public double porcentajeDesperdicio() { return 100.0 * desperdicioTotal() / ((long) paginasTotales() * bloque); }

    /** Dirección lógica donde empieza el segmento. Requisito: M3. */
    public long base(Segmento s) {
        return switch (s) {
            case TEXTO -> 0;
            case DATOS -> (long) paginas(Segmento.TEXTO) * bloque;
            case HEAP -> base(Segmento.DATOS) + (long) paginas(Segmento.DATOS) * bloque;
            case PILA -> LIMITE_VIRTUAL - (long) paginas(Segmento.PILA) * bloque;
        };
    }

    /** Primera dirección lógica fuera del segmento. Requisito: M3. */
    public long limite(Segmento s) { return base(s) + (long) paginas(s) * bloque; }

    /**
     * Segmento que contiene la dirección lógica, o null si cae en el hueco o fuera del espacio. Requisito:
     * M3.
     */
    public Segmento segmentoDe(long direccion) {
        for (Segmento s : Segmento.values())
            if (direccion >= base(s) && direccion < limite(s)) return s;
        return null;
    }
}
