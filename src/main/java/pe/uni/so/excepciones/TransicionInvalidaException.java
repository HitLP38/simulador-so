package pe.uni.so.excepciones;

import pe.uni.so.procesos.Estado;

/** Transición de estado fuera de las seis del modelo de 5 estados. Requisito: P1. */
public class TransicionInvalidaException extends SimuladorException {
    public TransicionInvalidaException(int pid, Estado desde, Estado hacia) {
        super("P" + pid + ": transición inválida " + desde + " -> " + hacia);
    }
}
