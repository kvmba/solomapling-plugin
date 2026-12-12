package soloMapling.ArtificialPlayer;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Random draws without replacement, with no immediate repeat at the end of a round. */
public final class DialogueRotation<T> {
    private final List<T> choices;
    private final int[] order;
    private int remaining;

    public DialogueRotation(List<T> choices) {
        this.choices = List.copyOf(choices);
        order = new int[this.choices.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        remaining = order.length;
    }

    public int size() {
        return order.length;
    }

    public synchronized T next() {
        if (order.length == 0) {
            return null;
        }
        int start = 0;
        if (remaining == 0) {
            remaining = order.length;
            // The preceding round's last draw was swapped into slot zero.
            start = order.length > 1 ? 1 : 0;
        }
        int slot = ThreadLocalRandom.current().nextInt(start, remaining);
        int chosen = order[slot];
        order[slot] = order[--remaining];
        order[remaining] = chosen;
        return choices.get(chosen);
    }
}
