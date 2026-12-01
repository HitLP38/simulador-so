package pe.uni.so.configuracion;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import pe.uni.so.excepciones.EventoInvalidoException;

/**
 * Lógica del gestor de máquinas, independiente de JavaFX. Sobre {@link RepositorioMaquinas} resuelve la
 * selección inicial, la validación del nombre, el renombrado, el nombre de las copias y el bloqueo de las
 * máquinas abiertas.
 * Requisito: G5.
 */
public class GestorMaquinas {

    public static final String PREFIJO_COPIA = "Copia de ";

    private final RepositorioMaquinas repositorio;
    private final Set<String> abiertas = new HashSet<>();      // claves de las máquinas con ventana abierta

    public GestorMaquinas(RepositorioMaquinas repositorio) {
        if (repositorio == null) throw new EventoInvalidoException("Falta el repositorio de máquinas");
        this.repositorio = repositorio;
    }

    public RepositorioMaquinas repositorio() { return repositorio; }

    /** Máquina por defecto primero y luego las demás por nombre. */
    public List<Maquina> maquinas() { return repositorio.listar(); }

    /** Índice a seleccionar: el de la máquina con ese nombre si existe; si no, 0 (la máquina por defecto). */
    public int indiceASeleccionar(String nombre) {
        if (nombre == null) return 0;
        List<Maquina> lista = maquinas();
        for (int i = 0; i < lista.size(); i++)
            if (mismaClave(lista.get(i).nombre(), nombre)) return i;
        return 0;
    }

    /** Archivos que no se pudieron leer, con el motivo. */
    public Map<Path, String> archivosDanados() { return repositorio.archivosDanados(); }

    public void eliminarArchivoDanado(Path archivo) { repositorio.eliminarArchivoDanado(archivo); }

    /**
     * Error del nombre escrito en el formulario, o vacío si es válido.
     * @param nombre texto escrito
     * @param nombreActual nombre de la máquina que se configura, o null si es nueva
     */
    public Optional<String> errorNombre(String nombre, String nombreActual) {
        if (nombre == null || nombre.isBlank()) return Optional.of("Escribe un nombre para la máquina");
        String n = nombre.strip();
        if (n.length() > Maquina.LARGO_MAXIMO_NOMBRE)
            return Optional.of("El nombre admite hasta " + Maquina.LARGO_MAXIMO_NOMBRE + " caracteres (" + n.length() + ")");
        boolean editaPorDefecto = nombreActual != null && mismaClave(nombreActual, Maquina.NOMBRE_POR_DEFECTO);
        if (editaPorDefecto)
            return n.equals(Maquina.NOMBRE_POR_DEFECTO) ? Optional.empty()
                    : Optional.of("La máquina por defecto no se puede renombrar; clónala para tener otra");
        if (mismaClave(n, Maquina.NOMBRE_POR_DEFECTO))
            return Optional.of("«" + n + "» está reservado para la máquina por defecto");
        if (RepositorioMaquinas.nombreReservadoPorWindows(n))
            return Optional.of("«" + n + "» es un nombre reservado por Windows (CON, PRN, AUX, NUL, COM0–9, LPT0–9); usa otro");
        if (nombreActual != null && mismaClave(n, nombreActual)) return Optional.empty();   // mismo archivo
        if (repositorio.existe(n)) return Optional.of("Ya existe una máquina llamada «" + n + "»");
        if (hayArchivoDanado(n))
            return Optional.of("Hay un archivo dañado con ese nombre (" + archivoDe(n) + "); elimínalo o usa otro nombre");
        return Optional.empty();
    }

    /** Guarda una máquina nueva con escritura exclusiva. */
    public Maquina crear(Maquina m) {
        exigirNombre(m.nombre(), null);
        repositorio.crear(m);
        return m;
    }

    /**
     * Guarda los cambios de una máquina. Si cambia el nombre, crea el archivo nuevo de forma exclusiva y
     * luego borra el anterior, de modo que un fallo no altera la máquina original.
     */
    public Maquina actualizar(String nombreActual, Maquina nueva) {
        Maquina actual = repositorio.buscar(nombreActual)
                .orElseThrow(() -> new EventoInvalidoException("No existe la máquina «" + nombreActual + "»"));
        exigirCerrada(actual.nombre(), "configurar");
        exigirNombre(nueva.nombre(), actual.nombre());
        if (mismaClave(actual.nombre(), nueva.nombre())) {
            repositorio.guardar(nueva);
        } else {
            repositorio.crear(nueva);
            repositorio.eliminar(actual.nombre());
        }
        return nueva;
    }

    /** Nombre libre para una copia: «Copia de X», «Copia de X (2)», …, recortado al largo máximo. */
    public String nombreParaCopia(String origen) {
        for (int n = 1; ; n++) {
            String sufijo = n == 1 ? "" : " (" + n + ")";
            int espacio = Maquina.LARGO_MAXIMO_NOMBRE - PREFIJO_COPIA.length() - sufijo.length();
            String base = origen.strip();
            if (base.length() > espacio) base = base.substring(0, espacio).strip();
            String candidato = PREFIJO_COPIA + base + sufijo;
            if (errorNombre(candidato, null).isEmpty()) return candidato;
        }
    }

    public Maquina clonar(String origen, String nuevoNombre) {
        exigirNombre(nuevoNombre, null);
        return repositorio.clonar(origen, nuevoNombre.strip());
    }

    public boolean sePuedeEliminar(String nombre) {
        return !mismaClave(nombre, Maquina.NOMBRE_POR_DEFECTO) && !estaAbierta(nombre);
    }

    public void eliminar(String nombre) {
        exigirCerrada(nombre, "eliminar");
        repositorio.eliminar(nombre);
    }

    /** Restaura la máquina por defecto; no se permite si está abierta. */
    public Maquina restaurarPorDefecto() {
        exigirCerrada(Maquina.NOMBRE_POR_DEFECTO, "restaurar");
        return repositorio.restaurarPorDefecto();
    }

    // Máquinas abiertas

    /** Registra la apertura de la máquina; devuelve false si ya estaba abierta. */
    public boolean abrir(String nombre) { return abiertas.add(RepositorioMaquinas.clave(nombre)); }

    public void cerrar(String nombre) { abiertas.remove(RepositorioMaquinas.clave(nombre)); }

    public boolean estaAbierta(String nombre) { return abiertas.contains(RepositorioMaquinas.clave(nombre)); }

    // Auxiliares

    private void exigirNombre(String nombre, String nombreActual) {
        errorNombre(nombre, nombreActual).ifPresent(e -> { throw new EventoInvalidoException(e); });
    }

    private void exigirCerrada(String nombre, String accion) {
        if (estaAbierta(nombre))
            throw new EventoInvalidoException("Cierra la ventana de «" + nombre + "» antes de " + accion + "la");
    }

    private boolean hayArchivoDanado(String nombre) {
        String archivo = archivoDe(nombre);
        return repositorio.archivosDanados().keySet().stream().anyMatch(p -> p.getFileName().toString().equals(archivo));
    }

    private static String archivoDe(String nombre) { return RepositorioMaquinas.clave(nombre) + RepositorioMaquinas.EXTENSION; }

    private static boolean mismaClave(String a, String b) {
        return RepositorioMaquinas.clave(a).equals(RepositorioMaquinas.clave(b));
    }
}
