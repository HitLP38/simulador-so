package pe.uni.so.procesos;

import java.util.Set;

/**
 * Modelo de 5 estados. Cada estado declara sus destinos válidos; las seis transiciones se definen solo aquí.
 * Requisito: P1.
 */
public enum Estado {
    NUEVO, LISTO, EJECUTANDO, BLOQUEADO, TERMINADO;

    public Set<Estado> siguientes() {
        return switch (this) {
            case NUEVO -> Set.of(LISTO);                             // admisión
            case LISTO -> Set.of(EJECUTANDO);                        // despacho
            case EJECUTANDO -> Set.of(LISTO, BLOQUEADO, TERMINADO);  // expropiación, E/S o fin
            case BLOQUEADO -> Set.of(LISTO);                         // fin de E/S
            case TERMINADO -> Set.of();
        };
    }

    public boolean puedePasarA(Estado destino) { return siguientes().contains(destino); }
}
