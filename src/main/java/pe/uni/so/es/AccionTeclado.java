package pe.uni.so.es;

import pe.uni.so.excepciones.ParametroInvalidoException;

/**
 * Señal del usuario al proceso que espera una lectura de teclado: C lo cancela (termina con E04) y Enter lo
 * deja continuar. Si vence el plazo del pedido, el proceso continúa.
 * Requisito: E9.
 */
public enum AccionTeclado {
    CANCELAR, CONTINUAR;

    public static AccionTeclado de(char tecla) {
        if (Character.toUpperCase(tecla) == 'C') return CANCELAR;
        if (tecla == '\n' || tecla == '\r') return CONTINUAR;
        throw new ParametroInvalidoException("Tecla no reconocida: use C para cancelar o Enter para continuar");
    }
}
