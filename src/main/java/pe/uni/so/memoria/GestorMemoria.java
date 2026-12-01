package pe.uni.so.memoria;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pe.uni.so.excepciones.AccesoIlegalException;
import pe.uni.so.excepciones.EventoInvalidoException;
import pe.uni.so.excepciones.MemoriaInsuficienteException;
import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Gestor de memoria con segmentación paginada. Al admitir un proceso, cada segmento recibe ⌈tamaño / B⌉
 * marcos en el hueco que elige la estrategia; si ningún hueco alcanza, el segmento se reparte en varios. Con
 * esos marcos se arma la tabla de páginas y se registra en la MMU.
 * Asignación dinámica: al admitir se cargan texto y datos completos, el heap vacío y una página de pila;
 * luego malloc hace crecer el heap y las llamadas, la pila.
 * Bajo demanda, cada proceso recibe una cuota proporcional de marcos y sus páginas empiezan inválidas; cada
 * fallo de página carga la página en su cuota y, si está llena, reemplaza una página del mismo proceso.
 * Requisito: I6, M1, M2, M3, M5, M6, M7.
 */
public class GestorMemoria {

    /** Marcos contiguos entregados a un segmento. */
    public record Tramo(int marcoInicial, int marcos) {}

    /** Estado de la memoria en un tick. Requisito: I6. */
    public record Muestra(int t, int libres, int ocupados, int huecos, int mayorHueco, long desperdicioInterno, int residentes) {
        /** Fragmentación externa: marcos libres fuera del hueco más grande. */
        public int fragmentacionExterna() { return libres - mayorHueco; }
    }

    private static final class Residente {
        final EspacioProceso espacio;
        final TablaPaginas tabla;
        final List<Tramo> tramos = new ArrayList<>();
        int paginasHeap, paginasPila;
        long heapUsado, pilaUsada;
        PoliticaFisica politica;                          // solo bajo demanda
        int[] propios;                                    // marco real de cada marco local de la cuota

        Residente(EspacioProceso espacio, TablaPaginas tabla) { this.espacio = espacio; this.tabla = tabla; }
    }

    /** Marcos contiguos que ocupa un proceso. */
    public record BloqueMarcos(int marcoInicial, int marcos, int pid) {}

    /**
     * Tramo de páginas consecutivas con los mismos bits y marcos consecutivos; {@code marcoInicial} es −1 si
     * no están en memoria.
     */
    public record TramoPaginas(long paginaInicial, int paginas, int marcoInicial, boolean valida, boolean referenciada,
                               boolean modificada) {
        public long paginaFinal() { return paginaInicial + paginas - 1; }

        /** Marco de una página del tramo, o −1 si no está en memoria. */
        public int marcoDe(long pagina) { return valida ? marcoInicial + (int) (pagina - paginaInicial) : -1; }
    }

    /** Base y límite de un segmento del espacio lógico. */
    public record LimitesSegmento(EspacioProceso.Segmento segmento, long base, long limite) {}

    /** Crecimiento del heap y la pila que se conserva mientras el proceso está suspendido. */
    private record Crecimiento(EspacioProceso espacio, int paginasHeap, int paginasPila, long heapUsado, long pilaUsada) {}

    private final MapaBits mapa;
    private final EstrategiaAsignacion estrategia;
    private final Mmu mmu;
    private final Map<Integer, Residente> residentes = new LinkedHashMap<>();
    private final Map<Integer, Crecimiento> suspendidos = new LinkedHashMap<>();
    private final Reemplazo reemplazo;                    // null: carga total al admitir
    private final Map<Integer, Integer> cuotas = new HashMap<>();
    private final Map<Integer, Integer> paginasDe = new HashMap<>();   // páginas de cada proceso con cuota
    private long comparaciones;
    private int fallosPagina;

    /** Con {@code reemplazo} distinto de null, la memoria trabaja bajo demanda con reemplazo local. */
    public GestorMemoria(MapaBits mapa, long bloque, EstrategiaAsignacion estrategia, Reemplazo reemplazo) {
        if (mapa == null || estrategia == null) throw new EventoInvalidoException("El gestor necesita mapa de bits y estrategia");
        this.mapa = mapa;
        this.estrategia = estrategia;
        this.mmu = new Mmu(bloque);                       // valida que B sea potencia de 2 entre 32 KiB y 2 MiB
        this.reemplazo = reemplazo;
    }

    public GestorMemoria(MapaBits mapa, long bloque, EstrategiaAsignacion estrategia) { this(mapa, bloque, estrategia, null); }

    public GestorMemoria(int marcos, long bloque, EstrategiaAsignacion estrategia) {
        this(new MapaBits(marcos), bloque, estrategia);
    }

    public GestorMemoria(int marcos, long bloque, EstrategiaAsignacion estrategia, Reemplazo reemplazo) {
        this(new MapaBits(marcos), bloque, estrategia, reemplazo);
    }

    /** Indica si la memoria trabaja bajo demanda. */
    public boolean bajoDemanda() { return reemplazo != null; }

    /**
     * Reparte los marcos entre los procesos: fᵢ = ⌊(sᵢ / S)·m⌋, sin superar las páginas que cada proceso
     * puede usar. Requisito: M7.
     */
    public void repartirCuotas(Map<Integer, EspacioProceso> procesos) {
        if (!bajoDemanda()) throw new EventoInvalidoException("Las cuotas solo se usan con paginación bajo demanda");
        if (procesos == null) throw new ParametroInvalidoException("Faltan los procesos para repartir marcos");
        List<Integer> pids = new ArrayList<>(procesos.keySet());
        int[] paginas = new int[pids.size()];
        for (int i = 0; i < paginas.length; i++) {
            EspacioProceso e = procesos.get(pids.get(i));
            if (e == null) throw new EventoInvalidoException("P" + pids.get(i) + " no tiene espacio de proceso");
            paginas[i] = e.paginasTotales();
        }
        int[] f = PoliticaFisica.cuotas(paginas, mapa.total());
        cuotas.clear();
        paginasDe.clear();
        for (int i = 0; i < f.length; i++) {
            cuotas.put(pids.get(i), Math.min(f[i], paginas[i]));
            paginasDe.put(pids.get(i), paginas[i]);
        }
    }

    /**
     * Cuota de un proceso que ingresa con la simulación en curso, con la misma regla proporcional (mínimo 1).
     * Las cuotas existentes no cambian; si no hay marcos libres, el proceso espera en Nuevo.
     * Requisito: M7, P18.
     */
    public void agregarCuota(int pid, EspacioProceso e) {
        if (!bajoDemanda()) throw new EventoInvalidoException("Las cuotas solo se usan con paginación bajo demanda");
        if (e == null) throw new EventoInvalidoException("P" + pid + " no tiene espacio de proceso");
        if (cuotas.containsKey(pid)) throw new EventoInvalidoException("P" + pid + " ya tiene cuota de marcos");
        long total = e.paginasTotales();
        for (int pidConCuota : cuotas.keySet()) total += paginasDe.getOrDefault(pidConCuota, 0);
        int f = (int) Math.max(1, e.paginasTotales() * (long) mapa.total() / total);
        cuotas.put(pid, Math.min(f, e.paginasTotales()));
        paginasDe.put(pid, e.paginasTotales());
    }

    /** Marcos asignados al proceso por la asignación proporcional. */
    public int cuota(int pid) {
        Integer f = cuotas.get(pid);
        if (f == null) throw new EventoInvalidoException("P" + pid + " no tiene cuota de marcos: falta repartirCuotas");
        return f;
    }

    /** Indica si el proceso recibió cuota. */
    public boolean tieneCuota(int pid) { return cuotas.containsKey(pid); }

    /** Marcos que ocupa el proceso: bajo demanda, sus páginas cargadas; con carga total, todos sus tramos. */
    public int marcosOcupados(int pid) {
        Residente r = residentes.get(pid);
        if (r == null) return 0;
        if (r.politica != null) return r.politica.ocupados();
        int n = 0;
        for (Tramo tr : r.tramos) n += tr.marcos();
        return n;
    }

    /** Indica si hay marcos libres suficientes para la carga inicial. */
    public boolean cabe(EspacioProceso e) { return paginasIniciales(e) <= mapa.libres(); }

    /**
     * Como {@link #cabe(EspacioProceso)}, pero considera el crecimiento de un proceso suspendido y, bajo
     * demanda, su cuota.
     */
    public boolean cabe(int pid, EspacioProceso e) { return marcosNecesarios(pid, e) <= mapa.libres(); }

    /** Marcos que el proceso ocupa al admitirse o reanudarse. */
    public int marcosNecesarios(int pid, EspacioProceso e) { return bajoDemanda() ? cuota(pid) : paginasAlCargar(pid, e); }

    /**
     * Páginas que se cargan al admitir: texto y datos completos, heap vacío y una página de pila. Requisito:
     * M2.
     */
    public static int paginasIniciales(EspacioProceso e) {
        return e.paginas(EspacioProceso.Segmento.TEXTO) + e.paginas(EspacioProceso.Segmento.DATOS) + 1;
    }

    /** Indica si el proceso cabría con la memoria vacía; si no, nunca podrá admitirse. */
    public boolean podriaCaber(EspacioProceso e) { return paginasIniciales(e) <= mapa.total(); }

    /** Como {@link #podriaCaber(EspacioProceso)}, considerando la cuota bajo demanda. */
    public boolean podriaCaber(int pid, EspacioProceso e) { return marcosNecesarios(pid, e) <= mapa.total(); }

    /** Páginas a cargar al admitir o reanudar. */
    private int paginasAlCargar(int pid, EspacioProceso e) {
        Crecimiento c = guardado(pid, e);
        if (c == null) return paginasIniciales(e);
        return e.paginas(EspacioProceso.Segmento.TEXTO) + e.paginas(EspacioProceso.Segmento.DATOS) + c.paginasHeap() + c.paginasPila();
    }

    /** Crecimiento guardado al suspender, si corresponde al mismo espacio. */
    private Crecimiento guardado(int pid, EspacioProceso e) {
        Crecimiento c = suspendidos.get(pid);
        return c != null && c.espacio() == e ? c : null;
    }

    /**
     * Entrega k marcos: si un hueco alcanza, la estrategia lo elige; si no, elige huecos sucesivos hasta
     * completar. Cuenta los huecos revisados.
     */
    public List<Tramo> asignarMarcos(int k) {
        if (k < 0) throw new EventoInvalidoException("No se pueden pedir " + k + " marcos");
        if (k > mapa.libres()) throw new MemoriaInsuficienteException(k, mapa.libres());
        List<Tramo> tramos = new ArrayList<>();
        int falta = k;
        while (falta > 0) {
            List<MapaBits.Hueco> huecos = mapa.huecos();
            List<Integer> tamanos = huecos.stream().map(MapaBits.Hueco::tamano).toList();
            EstrategiaAsignacion.Eleccion eleccion = estrategia.elegir(tamanos, falta);
            comparaciones += eleccion.comparaciones();
            if (eleccion.indice() < 0) {                     // ningún hueco alcanza: se usa uno parcial
                eleccion = estrategia.elegir(tamanos, 1);
                comparaciones += eleccion.comparaciones();
            }
            MapaBits.Hueco h = huecos.get(eleccion.indice());
            int n = Math.min(falta, h.tamano());
            mapa.ocupar(h.inicio(), n);
            tramos.add(new Tramo(h.inicio(), n));
            falta -= n;
        }
        return tramos;
    }

    /** Admisión: asigna marcos a cada segmento, arma la tabla de páginas y la registra en la MMU. */
    public TablaPaginas asignar(int pid, EspacioProceso e) {
        if (e == null) throw new EventoInvalidoException("P" + pid + " no tiene espacio de proceso");
        if (residentes.containsKey(pid)) throw new EventoInvalidoException("P" + pid + " ya tiene memoria asignada");
        if (e.bloque() != mmu.bloque())
            throw new EventoInvalidoException("P" + pid + ": su página (" + e.bloque() + " B) no coincide con el marco (" + mmu.bloque() + " B)");
        if (!cabe(pid, e)) throw new MemoriaInsuficienteException(marcosNecesarios(pid, e), mapa.libres());

        Crecimiento c = guardado(pid, e);                             // al reanudar recupera el crecimiento previo
        Residente r = new Residente(e, new TablaPaginas());
        if (bajoDemanda()) {                                          // bajo demanda se reserva la cuota; las páginas se cargan con los fallos
            int cuota = cuota(pid);
            r.politica = new PoliticaFisica(reemplazo, cuota);
            r.propios = new int[cuota];
            int i = 0;
            for (Tramo tr : asignarMarcos(cuota)) {
                r.tramos.add(tr);
                for (int k = 0; k < tr.marcos(); k++) r.propios[i++] = tr.marcoInicial() + k;
            }
        }
        ubicar(r, e.base(EspacioProceso.Segmento.TEXTO) / e.bloque(), e.paginas(EspacioProceso.Segmento.TEXTO));
        ubicar(r, e.base(EspacioProceso.Segmento.DATOS) / e.bloque(), e.paginas(EspacioProceso.Segmento.DATOS));
        if (c == null) {
            ubicar(r, paginaTopePila(e) - 1, 1);                      // la pila empieza en su página más alta
            r.paginasPila = 1;
        } else {
            if (c.paginasHeap() > 0) ubicar(r, e.base(EspacioProceso.Segmento.HEAP) / e.bloque(), c.paginasHeap());
            ubicar(r, paginaTopePila(e) - c.paginasPila(), c.paginasPila());
            r.paginasHeap = c.paginasHeap();
            r.paginasPila = c.paginasPila();
            r.heapUsado = c.heapUsado();
            r.pilaUsada = c.pilaUsada();
        }
        mmu.registrar(pid, e, r.tabla);
        residentes.put(pid, r);
        suspendidos.remove(pid);
        return r.tabla;
    }

    /**
     * malloc: el heap crece hacia arriba. Si supera su tamaño máximo o no hay marcos, devuelve false y no
     * cambia nada.
     */
    public boolean crecerHeap(int pid, long bytes) {
        if (bytes <= 0) throw new ParametroInvalidoException("malloc necesita más de 0 bytes (" + bytes + ")");
        Residente r = exigir(pid);
        if (bytes > r.espacio.tamano(EspacioProceso.Segmento.HEAP) - r.heapUsado) return false;   // comparación sin suma para evitar desbordamiento
        long nuevo = r.heapUsado + bytes;
        int necesarias = Math.toIntExact(MapaBits.bloques(nuevo, r.espacio.bloque())) - r.paginasHeap;
        if (!bajoDemanda() && necesarias > mapa.libres()) return false;
        if (necesarias > 0) {
            ubicar(r, r.espacio.base(EspacioProceso.Segmento.HEAP) / r.espacio.bloque() + r.paginasHeap, necesarias);
            r.paginasHeap += necesarias;
        }
        r.heapUsado = nuevo;
        return true;
    }

    /**
     * Apila {@code bytes}: la pila crece hacia abajo. Superar su tamaño es un desbordamiento (E01); sin
     * marcos libres no puede crecer.
     */
    public void crecerPila(int pid, long bytes) {
        if (bytes <= 0) throw new ParametroInvalidoException("Una llamada apila más de 0 bytes (" + bytes + ")");
        Residente r = exigir(pid);
        EspacioProceso e = r.espacio;
        if (bytes > e.tamano(EspacioProceso.Segmento.PILA) - r.pilaUsada)                       // comparación sin suma para evitar desbordamiento
            throw new AccesoIlegalException(pid, e.base(EspacioProceso.Segmento.PILA) - 1);
        long nuevo = r.pilaUsada + bytes;
        int necesarias = Math.toIntExact(MapaBits.bloques(nuevo, e.bloque())) - r.paginasPila;
        if (!bajoDemanda() && necesarias > mapa.libres()) throw new MemoriaInsuficienteException(necesarias, mapa.libres());
        if (necesarias > 0) {
            ubicar(r, paginaTopePila(e) - r.paginasPila - necesarias, necesarias);
            r.paginasPila += necesarias;
        }
        r.pilaUsada = nuevo;
    }

    /**
     * Acceso del proceso a memoria. Bajo demanda, cada fallo de página carga la página en su cuota y el
     * acceso continúa; con carga total, el fallo se propaga.
     * Las páginas se recorren una vez y en orden; si un reemplazo expulsa una página anterior del mismo
     * acceso, el recorrido vuelve a ella.
     * Requisito: M1, M4.
     */
    public Mmu.Traduccion acceder(int pid, long direccion, int bytes, boolean escritura) {
        Residente r = exigir(pid);
        mmu.validar(pid, direccion, bytes);                          // primero valida protección y existencia de páginas
        if (r.politica == null) return mmu.traducir(pid, direccion, bytes, escritura);   // carga total: el fallo se propaga
        long primera = mmu.pagina(direccion), ultima = mmu.pagina(direccion + bytes - 1);
        if (ultima - primera + 1 > r.politica.cuota())
            throw new MemoriaInsuficienteException((int) Math.min(ultima - primera + 1, Integer.MAX_VALUE), r.politica.cuota());
        long sinReferenciar = primera;                                // primera página del acceso aún no referenciada
        for (long p = primera; p <= ultima; ) {
            if (r.tabla.entrada(p).valida()) { p++; continue; }
            for (long q = sinReferenciar; q < p; q++) r.politica.referenciar(q);   // el prefijo residente se referencia para que LRU no lo expulse
            sinReferenciar = Math.max(sinReferenciar, p + 1);       // cada página se referencia una sola vez
            long victima = atenderFallo(r, p);
            p = victima >= primera && victima < p ? victima : p + 1;  // si salió una página anterior del acceso, se vuelve a ella
        }
        Mmu.Traduccion t = mmu.traducir(pid, direccion, bytes, escritura);   // sin fallos pendientes: traduce y marca R y M
        for (long p = primera; p <= ultima; p++) r.politica.referenciar(p);
        return t;
    }

    /**
     * Carga la página en un marco de la cuota; si está llena, la víctima pasa a inválida. Devuelve la página
     * expulsada o −1.
     */
    private long atenderFallo(Residente r, long pagina) {
        PoliticaFisica.Referencia ref = r.politica.referenciar(pagina);
        if (ref.victima() >= 0) r.tabla.invalidar(ref.victima());
        r.tabla.cargar(pagina, r.propios[ref.marco()]);
        fallosPagina++;
        return ref.victima();
    }

    /** Carga total: asigna marcos a las páginas. Bajo demanda: solo las registra como inválidas. */
    private void ubicar(Residente r, long pagina, int paginas) {
        if (r.politica == null) { cargar(r, pagina, paginas); return; }
        for (int i = 0; i < paginas; i++) r.tabla.registrar(pagina + i);
    }

    /** Asigna marcos y los registra en la tabla a partir de la página indicada. */
    private void cargar(Residente r, long pagina, int paginas) {
        for (Tramo tr : asignarMarcos(paginas)) {
            r.tabla.cargarContiguo(pagina, tr.marcos(), tr.marcoInicial());
            pagina += tr.marcos();
            r.tramos.add(tr);
        }
    }

    private static long paginaTopePila(EspacioProceso e) { return EspacioProceso.LIMITE_VIRTUAL / e.bloque(); }

    private Residente exigir(int pid) {
        Residente r = residentes.get(pid);
        if (r == null) throw new EventoInvalidoException("P" + pid + " no tiene memoria asignada");
        return r;
    }

    /** Libera los marcos del proceso y descarta su crecimiento guardado. */
    public void liberar(int pid) {
        Residente r = residentes.remove(pid);
        if (r == null) throw new EventoInvalidoException("P" + pid + " no tiene memoria asignada");
        for (Tramo tr : r.tramos) mapa.liberar(tr.marcoInicial(), tr.marcos());
        mmu.olvidar(pid);
        suspendidos.remove(pid);
    }

    /**
     * Swap-out: libera los marcos y guarda el crecimiento del heap y la pila para restaurarlo al reanudar.
     * Requisito: P5, M2.
     */
    public void suspender(int pid) {
        Residente r = exigir(pid);
        liberar(pid);
        suspendidos.put(pid, new Crecimiento(r.espacio, r.paginasHeap, r.paginasPila, r.heapUsado, r.pilaUsada));
    }

    public boolean residente(int pid) { return residentes.containsKey(pid); }
    public List<Tramo> tramos(int pid) { Residente r = residentes.get(pid); return r == null ? List.of() : List.copyOf(r.tramos); }
    public long heapUsado(int pid) { return exigir(pid).heapUsado; }
    public long pilaUsada(int pid) { return exigir(pid).pilaUsada; }
    public int paginasHeap(int pid) { return exigir(pid).paginasHeap; }
    public int paginasPila(int pid) { return exigir(pid).paginasPila; }

    /** Fragmentación interna de los procesos residentes según su ocupación actual. Requisito: I5. */
    public long desperdicioInterno() {
        long total = 0;
        for (Residente r : residentes.values()) {
            EspacioProceso e = r.espacio;
            total += e.desperdicio(EspacioProceso.Segmento.TEXTO) + e.desperdicio(EspacioProceso.Segmento.DATOS);
            total += (long) r.paginasHeap * e.bloque() - r.heapUsado;
            total += (long) r.paginasPila * e.bloque() - r.pilaUsada;
        }
        return total;
    }

    /** Estado de la memoria en el instante t. Requisito: I6. */
    public Muestra muestra(int t) {
        List<MapaBits.Hueco> huecos = mapa.huecos();                  // una sola pasada por el mapa de bits
        int libres = huecos.stream().mapToInt(MapaBits.Hueco::tamano).sum();
        int mayor = huecos.stream().mapToInt(MapaBits.Hueco::tamano).max().orElse(0);
        return new Muestra(t, libres, mapa.total() - libres, huecos.size(), mayor, desperdicioInterno(), residentes.size());
    }

    public MapaBits mapa() { return mapa; }
    public Mmu mmu() { return mmu; }
    public EstrategiaAsignacion estrategia() { return estrategia; }
    public long comparaciones() { return comparaciones; }
    public Reemplazo reemplazo() { return reemplazo; }
    /** Fallos de página atendidos en la simulación. */
    public int fallosPagina() { return fallosPagina; }
    /** Marcos ocupados, agrupados en bloques contiguos por proceso. */
    public List<BloqueMarcos> ocupacion() {
        List<BloqueMarcos> bloques = new ArrayList<>();
        for (Map.Entry<Integer, Residente> e : residentes.entrySet())
            for (Tramo tr : e.getValue().tramos) bloques.add(new BloqueMarcos(tr.marcoInicial(), tr.marcos(), e.getKey()));
        bloques.sort(java.util.Comparator.comparingInt(BloqueMarcos::marcoInicial));
        List<BloqueMarcos> unidos = new ArrayList<>();
        for (BloqueMarcos b : bloques) {
            int u = unidos.size() - 1;
            if (u >= 0 && unidos.get(u).pid() == b.pid() && unidos.get(u).marcoInicial() + unidos.get(u).marcos() == b.marcoInicial())
                unidos.set(u, new BloqueMarcos(unidos.get(u).marcoInicial(), unidos.get(u).marcos() + b.marcos(), b.pid()));
            else unidos.add(b);
        }
        return List.copyOf(unidos);
    }

    /** Tabla de páginas del proceso, comprimida en tramos que no cruzan segmentos. */
    public List<TramoPaginas> tablaComprimida(int pid) {
        Residente res = exigir(pid);
        List<TramoPaginas> r = new ArrayList<>();
        TramoPaginas actual = null;
        EspacioProceso.Segmento segActual = null;
        for (Map.Entry<Long, TablaPaginas.Entrada> e : res.tabla.entradas().entrySet()) {
            long p = e.getKey();
            TablaPaginas.Entrada x = e.getValue();
            int marco = x.valida() ? x.marco() : -1;
            EspacioProceso.Segmento seg = res.espacio.segmentoDe(p * res.espacio.bloque());
            if (actual != null && seg == segActual && actual.paginaFinal() + 1 == p && actual.valida() == x.valida()
                    && actual.referenciada() == x.referenciada() && actual.modificada() == x.modificada()
                    && (!x.valida() || actual.marcoInicial() + actual.paginas() == marco))
                actual = new TramoPaginas(actual.paginaInicial(), actual.paginas() + 1, actual.marcoInicial(), x.valida(),
                        x.referenciada(), x.modificada());
            else {
                if (actual != null) r.add(actual);
                actual = new TramoPaginas(p, 1, marco, x.valida(), x.referenciada(), x.modificada());
                segActual = seg;
            }
        }
        if (actual != null) r.add(actual);
        return List.copyOf(r);
    }

    /** Base y límite de cada segmento del proceso. */
    public List<LimitesSegmento> segmentos(int pid) {
        EspacioProceso e = exigir(pid).espacio;
        List<LimitesSegmento> r = new ArrayList<>();
        for (EspacioProceso.Segmento s : EspacioProceso.Segmento.values()) r.add(new LimitesSegmento(s, e.base(s), e.limite(s)));
        return List.copyOf(r);
    }

    /** Página que saldría con el próximo fallo del proceso, o −1. */
    public long proximaVictima(int pid) {
        Residente r = exigir(pid);
        return r.politica == null ? -1 : r.politica.proximaVictima();
    }

    /** Página contenida en cada marco de la cuota (null: libre). */
    public List<Long> marcosDe(int pid) {
        Residente r = exigir(pid);
        if (r.politica == null) throw new EventoInvalidoException("Sin paginación bajo demanda no hay cuota por proceso");
        return r.politica.marcos();
    }
}
