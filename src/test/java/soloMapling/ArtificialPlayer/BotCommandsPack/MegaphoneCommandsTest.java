package soloMapling.ArtificialPlayer.BotCommandsPack;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static soloMapling.ArtificialPlayer.BotCommandsPack.MegaphoneCommands.avatarLines;

class MegaphoneCommandsTest {
    @Test
    void chineseBroadcastFitsTheFourPacketFields() {
        assertEquals(List.of("问一下老玩家，", "你们还记得第一", "件舍不得卖的装", "备吗？"),
                avatarLines("问一下老玩家，你们还记得第一件舍不得卖的装备吗？"));
    }

    @Test
    void mixedTextFitsAt96PixelsButWrapsAt97() {
        assertEquals(List.of("一二三四五六WF", "七", "", ""), avatarLines("一二三四五六WF七"));
        assertEquals(List.of("一二三四五六七", "F", "", ""), avatarLines("一二三四五六七F"));
    }

    @Test
    void ellipsisFitsInsideTheFourthRowOnlyWhenTextIsOmitted() {
        String row = "一二三四五六七";
        String full = row.repeat(4);
        assertEquals(List.of(row, row, row, row), avatarLines(full));
        assertEquals(List.of(row, row, row, "一二三四五六..."), avatarLines(full + "八"));
    }

    @Test
    void explicitBreaksAndNarrowLettersShareTheSameFourRows() {
        assertEquals(List.of("甲", "乙", "丙", "i".repeat(29) + "..."),
                avatarLines("甲\r\n乙\n丙\r" + "i".repeat(33)));
    }
}
