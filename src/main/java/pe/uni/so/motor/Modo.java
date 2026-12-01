package pe.uni.so.motor;

/**
 * Bit de modo de la CPU. Es un registro del procesador: pasa a KERNEL con cada interrupción o llamada al
 * sistema y vuelve a USUARIO cuando el despachador entrega la CPU a un proceso.
 * Requisito: P8.
 */
public enum Modo { USUARIO, KERNEL }
