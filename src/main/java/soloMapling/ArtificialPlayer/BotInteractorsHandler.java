package soloMapling.ArtificialPlayer;

import org.gms.client.Character;
import soloMapling.ArtificialPlayer.BotMessagingSystem.ChatMessage;

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class BotInteractorsHandler {

    // Chat dispatch and the bot tick share these lists. They are also the routing records.
    private final CopyOnWriteArrayList<Character> respondant = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Character> inquirer = new CopyOnWriteArrayList<>();

    public List<Character> getListRespondants() {
        return respondant;
    }

    public List<Character> getListInquirer() {
        return inquirer;
    }

    public void setRespondant(Character respondant) {
        this.respondant.addIfAbsent(respondant);
    }

    public Character getRespondant() {
        Iterator<Character> snapshot = respondant.iterator();
        return snapshot.hasNext() ? snapshot.next() : null;
    }

    public boolean isRespondant(Character character) {
        return this.respondant.contains(character);
    }

    public void removeRespondant(Character character) {
        respondant.remove(character);
    }

    public void resetRespondant() {
        respondant.clear();
    }

    public void setInquirer(Character inquirer) {
        if (!inquirer.isAwayFromWorld()) {
            this.inquirer.addIfAbsent(inquirer);
        }
    }

    public Character getInquirer() {
        Iterator<Character> snapshot = inquirer.iterator();
        return snapshot.hasNext() ? snapshot.next() : null;
    }

    /**
     * Take the next pending inquirer, removing it in the same step.
     *
     * <p>The old "isEmpty() then get(0) then remove(...)" sequence in the host-bot transition was a
     * check-then-act race: two chat threads (or a chat thread and the tick) could both see a non-empty
     * list, and the second one then removed somebody else's entry - or read index 0 of a list the
     * other had just emptied. Callers that want "the player waiting for me" must use this instead.
     */
    public Character pollInquirer() {
        for (;;) {
            Iterator<Character> it = inquirer.iterator();
            if (!it.hasNext()) {
                return null;
            }
            Character first = it.next();
            if (inquirer.remove(first)) {
                return first;
            }
            // somebody else consumed it between the snapshot and the remove; retry
        }
    }

    public boolean isInquirer(Character character) {
        return this.inquirer.contains(character);
    }

    public void removeInquirer(Character character) {
        inquirer.remove(character);
    }

    public void resetInquirer() {
        inquirer.clear();
    }

    public void discardOfflineInquirers() {
        if (!inquirer.isEmpty()) {
            inquirer.removeIf(Character::isAwayFromWorld);
        }
    }

    public boolean isMessageFromRespondant(ChatMessage message) {
        return message.getSender() == getRespondant();
    }

}
