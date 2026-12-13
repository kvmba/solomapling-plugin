package soloMapling.ArtificialPlayer.BotCommandsPack;

import org.gms.client.Character;
import org.gms.client.inventory.Item;
import org.gms.net.server.Server;
import org.gms.server.maps.MapleTVEffect;
import org.gms.util.PacketCreator;

import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;

import static soloMapling.server.SoloMaplingUtilities.channel;
import static soloMapling.server.SoloMaplingUtilities.getRandomElement;
import static soloMapling.server.SoloMaplingUtilities.world;

public class MegaphoneCommands {

    private final static List<Integer> AvatarMegaphoneItems = List.of(5390000, 5390001, 5390002, 5390005, 5390006);
    private final static List<Integer> MapleTVItems = List.of(5075000, 5075001, 5075002);
    private final static List<Integer> MapleTVPartnerItems = List.of(5075001, 5075002);

    // GMS083 wraps at >= 97 px. The avatar panel draws four pre-split lines in Arial 12 bold.
    private static final int AVATAR_LINE_WIDTH = 96;
    private static final int FULL_WIDTH_ADVANCE = 13;
    // Win32 GDI advances for printable ASCII in that font, independent of server fonts.
    private static final byte[] AVATAR_ASCII_WIDTHS = {
            3, 3, 6, 7, 7, 9, 9, 3, 4, 4, 5, 7, 3, 4, 3, 3, // 0x20-2F
            7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 3, 3, 7, 7, 7, 7, // 0x30-3F
            12, 8, 8, 8, 8, 7, 6, 8, 8, 3, 7, 8, 7, 10, 8, 9, // 0x40-4F
            8, 9, 8, 8, 7, 8, 8, 12, 8, 7, 7, 4, 3, 4, 7, 7, // 0x50-5F
            4, 7, 7, 7, 7, 7, 4, 7, 7, 3, 3, 7, 3, 11, 7, 7, // 0x60-6F
            7, 7, 5, 7, 4, 7, 6, 10, 7, 6, 6, 5, 3, 5, 7 // 0x70-7E
    };
    private static final int AVATAR_ELLIPSIS_WIDTH = 3 * AVATAR_ASCII_WIDTHS['.' - ' '];

    public static void BotItemMegaphone(Character fakechar, String message, Item item) {
        String msg = fakechar.getName() + " : " + message; // medal + // optional medal
        boolean whisper = true;
        Server.getInstance().broadcastMessage(world.getId(), PacketCreator.itemMegaphone(msg, whisper, channel.getId(), item));
    }

    public static void BotGachaponMegaphone(Character fakechar, Item item) {
        String map = fakechar.getMap().getMapName();
        Server.getInstance().broadcastMessage(world.getId(), PacketCreator.gachaponMessage(item, map, fakechar));
    }

    private static void BotSuperMegaphone(Character fakechar, String msg, boolean ear) {
        Server.getInstance().broadcastMessage(world.getId(), PacketCreator.serverNotice(3, channel.getId(), fakechar.getName() + " : " + msg, ear));
    }

    public static void BotSuperMegaphone(Character fakechar, String msg) {
        BotSuperMegaphone(fakechar, msg, true);
    }

    public static void BotAvatarMegaphone(Character fakechar, String message) {
        int itemId = getRandomElement(AvatarMegaphoneItems);
        Server.getInstance().broadcastMessage(world.getId(),
                PacketCreator.getAvatarMega(fakechar, "", channel.getId(), itemId, avatarLines(message), true));
    }

    private static void BotMapleTVFull(Character fakechar, String msg, int itemId, Character partner) {
        int tvType = itemId % 10;
        if (tvType != 4) {
            partner = partner;
        }
        LinkedList messages = stringTo5LineLinkedList(msg);
        MapleTVEffect.broadcastMapleTVIfNotActive(fakechar, partner, messages, tvType);
    }

    public static void BotMapleTV(Character fakechar, String msg) {
        int itemId = getRandomElement(MapleTVItems);
        BotMapleTVFull(fakechar, msg, itemId, null);
    }

    public static void BotMapleTVPartner(Character fakechar, String msg, Character partner) {
        int itemId = getRandomElement(MapleTVPartnerItems);
        BotMapleTVFull(fakechar, msg, itemId, partner);
    }

    /*
    Utility Code for Megaphone Commands
     */
    
    private static LinkedList<String> stringToLinkedList(String message, int lineCount, int charsPerLine) {
        LinkedList<String> list = new LinkedList<>();

        // Handle null input safely
        if (message == null) {
            message = "";
        }

        // Add each chunk of the string to the list
        for (int i = 0; i < lineCount; i++) {
            int startIndex = i * charsPerLine;

            // If we've reached the end of the string, add empty strings to fill remaining lines
            if (startIndex >= message.length()) {
                list.add("");
            } else {
                int endIndex = Math.min(startIndex + charsPerLine, message.length());
                list.add(message.substring(startIndex, endIndex));
            }
        }

        return list;
    }

    // SET_AVATAR_MEGAPHONE always carries four strings, including any empty trailing rows.
    static List<String> avatarLines(String message) {
        if (message == null) {
            message = "";
        }
        String[] lines = new String[4];
        int offset = 0;
        for (int i = 0; i < lines.length; i++) {
            int start = offset;
            int ellipsisEnd = start;
            int width = 0;
            while (offset < message.length()) {
                int c = message.codePointAt(offset);
                if (c == '\r' || c == '\n') {
                    break;
                }
                width += c >= ' ' && c <= '~' ? AVATAR_ASCII_WIDTHS[c - ' '] : FULL_WIDTH_ADVANCE;
                if (width > AVATAR_LINE_WIDTH) {
                    break;
                }
                offset += java.lang.Character.charCount(c);
                if (width <= AVATAR_LINE_WIDTH - AVATAR_ELLIPSIS_WIDTH) {
                    ellipsisEnd = offset;
                }
            }
            int end = offset;
            if (message.startsWith("\r", offset)) offset++;
            if (message.startsWith("\n", offset)) offset++;
            lines[i] = i == lines.length - 1 && offset < message.length()
                    ? message.substring(start, ellipsisEnd) + "..."
                    : message.substring(start, end);
        }
        return Arrays.asList(lines);
    }

    private static LinkedList<String> stringTo5LineLinkedList(String message) {
        return stringToLinkedList(message, 5, 20);
    }

}
