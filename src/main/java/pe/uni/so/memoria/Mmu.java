package pe.uni.so.memoria;

import java.util.HashMap;
import java.util.Map;
import pe.uni.so.excepciones.AccesoIlegalException;
import pe.uni.so.excepciones.EventoInvalidoException;
import pe.uni.so.excepciones.FalloPaginaException;

/**
 * Unidad de gestión de memoria (MMU). Traduce una dirección virtual: valida que el acceso caiga en un solo
 * segmento (si no, 0x0D y E01); obtiene página y desplazamiento; consulta la tabla de páginas (página
 * inexistente: acceso ilegal; página inválida: fallo 0x0E); y calcula la física como marco × B +
 * desplazamiento, marcando los bits R y M.
 * Requisito: M4.
 */
public class Mmu {

    /** Resultado de una traducción. */
    public record Traduccion(long pagina, long desplazamiento, int marco, long fisica) {}

    private record Contexto(EspacioProceso espacio, TablaPaginas tabla) {}

    private final long bloque;
    private final int bitsDesplazamiento;
    private final Map<Integer, Contexto> procesos = new HashMap<>();

    public Mmu(long bloque) {
        MapaBits.validarBloque(bloque);
        this.bloque = bloque;
        this.bitsDesplazamiento = Long.numberOfTrailingZeros(bloque);
    }

    /** Registra el espacio y la tabla de páginas del proceso. */
    public void registrar(int pid, EspacioProceso espacio, TablaPaginas tabla) {
        if (espacio == null || tabla == null)
            throw new EventoInvalidoException("P" + pid + ": se requiere su espacio virtual y su tabla de páginas");
        if (espacio.bloque() != bloque)
            throw new EventoInvalidoException("P" + pid + ": su página (" + espacio.bloque() + " B) no coincide con el marco (" + bloque + " B)");
        procesos.put(pid, new Contexto(espacio, tabla));
    }

    public void olvidar(int pid) { procesos.remove(pid); }

    public long pagina(long direccion) { return direccion >>> bitsDesplazamiento; }
    public long desplazamiento(long direccion) { return direccion & (bloque - 1); }

    /** Traduce una lectura de 1 byte. */
    public Traduccion traducir(int pid, long direccion) { return traducir(pid, direccion, 1, false); }

    /**
     * Traduce un acceso de {@code bytes} bytes, que deben caer en un mismo segmento y en páginas cargadas.
     */
    public Traduccion traducir(int pid, long direccion, int bytes, boolean escritura) {
        validar(pid, direccion, bytes);
        Contexto c = procesos.get(pid);
        long primera = pagina(direccion), ultima = pagina(direccion + bytes - 1);
        for (long p = primera; p <= ultima; p++)          // luego verifica que estén en memoria (bit inválido: fallo de página)
            if (!c.tabla().entrada(p).valida()) throw new FalloPaginaException(pid, p);
        for (long p = primera; p <= ultima; p++) c.tabla().entrada(p).marcarUso(escritura);

        TablaPaginas.Entrada e = c.tabla().entrada(primera);
        return new Traduccion(primera, desplazamiento(direccion), e.marco(), (long) e.marco() * bloque + desplazamiento(direccion));
    }

    /**
     * Valida sin modificar nada: el acceso debe caer completo en un segmento y sus páginas deben existir en
     * la tabla; si no, es un acceso ilegal.
     */
    public void validar(int pid, long direccion, int bytes) {
        Contexto c = procesos.get(pid);
        if (c == null) throw new EventoInvalidoException("P" + pid + " no tiene tabla de páginas en la MMU");
        if (bytes < 1) throw new EventoInvalidoException("Un acceso debe ser de al menos 1 byte");
        EspacioProceso.Segmento s = c.espacio().segmentoDe(direccion);
        if (s == null || bytes > c.espacio().limite(s) - direccion) throw new AccesoIlegalException(pid, direccion);
        for (long p = pagina(direccion), ultima = pagina(direccion + bytes - 1); p <= ultima; p++)
            if (c.tabla().entrada(p) == null) throw new AccesoIlegalException(pid, direccion);
    }

    public long bloque() { return bloque; }
}
