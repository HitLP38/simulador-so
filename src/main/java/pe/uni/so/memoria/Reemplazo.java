package pe.uni.so.memoria;

/** Algoritmo de reemplazo local de páginas. Requisito: M7. */
public enum Reemplazo {
    /** Sale la página cargada hace más tiempo. Puede presentar la anomalía de Belady. */
    FIFO,
    /** Sale la página usada hace más tiempo. No presenta la anomalía de Belady. */
    LRU
}
