package pe.uni.so.memoria;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Política de asignación de memoria física por proceso: asignación proporcional fᵢ = ⌊(sᵢ / S)·m⌋ (mínimo 1)
 * y reemplazo local FIFO o LRU dentro de la cuota.
 * Los marcos se numeran localmente de 0 a cuota − 1.
 * Requisito: M7.
 */
public class PoliticaFisica {

    /**
     * Resultado de una referencia: si hubo fallo, el marco local usado y la página expulsada (−1 si ninguna).
     */
    public record Referencia(boolean fallo, int marco, long victima) {}

    private final Reemplazo reemplazo;
    private final long[] paginas;          // página de cada marco local (−1: libre)
    private final long[] ultimoUso;        // LRU: instante de la última referencia
    private final long[] llegada;          // FIFO: instante de carga
    private final Map<Long, Integer> ubicacion = new HashMap<>();   // página → marco local
    private int ocupados;                  // los marcos libres se ocupan en orden
    private long reloj;
    private int fallos, reemplazos;

    public PoliticaFisica(Reemplazo reemplazo, int marcos) {
        if (reemplazo == null) throw new ParametroInvalidoException("Falta el algoritmo de reemplazo (FIFO o LRU)");
        if (marcos < 1) throw new ParametroInvalidoException("La cuota de marcos debe ser ≥ 1 (" + marcos + ")");
        this.reemplazo = reemplazo;
        this.paginas = new long[marcos];
        this.ultimoUso = new long[marcos];
        this.llegada = new long[marcos];
        Arrays.fill(paginas, -1);
    }

    /**
     * Cuotas proporcionales con mínimo de 1 marco. Los marcos sobrantes por redondeo quedan libres; si el
     * mínimo hace superar m, se descuenta de las cuotas mayores.
     */
    public static int[] cuotas(int[] paginas, int m) {
        if (paginas == null || paginas.length == 0) throw new ParametroInvalidoException("No hay procesos para repartir marcos");
        if (m < paginas.length) throw new ParametroInvalidoException("Con " + m + " marcos no alcanza 1 por proceso (" + paginas.length + ")");
        long total = 0;
        for (int s : paginas) {
            if (s < 1) throw new ParametroInvalidoException("Cada proceso tiene al menos 1 página (" + s + ")");
            total += s;
        }
        int[] f = new int[paginas.length];
        long suma = 0;
        for (int i = 0; i < paginas.length; i++) suma += f[i] = (int) Math.max(1, paginas[i] * (long) m / total);
        while (suma > m) {                                 // el mínimo puede superar m: se descuenta de la mayor cuota
            int mayor = 0;
            for (int i = 1; i < f.length; i++) if (f[i] > f[mayor]) mayor = i;
            f[mayor]--;
            suma--;
        }
        return f;
    }

    /**
     * Referencia una página: si está en un marco es un acierto; si no, ocupa un marco libre o reemplaza a la
     * víctima.
     */
    public Referencia referenciar(long pagina) {
        if (pagina < 0) throw new ParametroInvalidoException("Página negativa: " + pagina);
        reloj++;
        Integer residente = ubicacion.get(pagina);
        if (residente != null) {
            ultimoUso[residente] = reloj;
            return new Referencia(false, residente, -1);
        }
        fallos++;
        int marco;
        long victima = -1;
        if (ocupados < paginas.length) marco = ocupados++;             // queda un marco libre en la cuota
        else {
            marco = victima();
            victima = paginas[marco];
            ubicacion.remove(victima);
            reemplazos++;
        }
        paginas[marco] = pagina;
        ubicacion.put(pagina, marco);
        llegada[marco] = reloj;
        ultimoUso[marco] = reloj;
        return new Referencia(true, marco, victima);
    }

    /** Marco de la víctima: la más antigua (FIFO) o la de uso más lejano (LRU). */
    private int victima() {
        long[] criterio = reemplazo == Reemplazo.FIFO ? llegada : ultimoUso;
        int v = 0;
        for (int i = 1; i < criterio.length; i++) if (criterio[i] < criterio[v]) v = i;
        return v;
    }

    /** Contenido de cada marco local (null: libre). */
    public List<Long> marcos() {
        List<Long> foto = new ArrayList<>();
        for (long p : paginas) foto.add(p < 0 ? null : p);
        return Collections.unmodifiableList(foto);
    }

    /** Página que saldría con el próximo fallo, o −1 si hay marcos libres. */
    public long proximaVictima() { return ocupados < paginas.length ? -1 : paginas[victima()]; }

    public Reemplazo reemplazo() { return reemplazo; }
    public int cuota() { return paginas.length; }
    /** Marcos de la cuota ocupados. */
    public int ocupados() { return ocupados; }
    public int fallos() { return fallos; }
    public int reemplazos() { return reemplazos; }
}
