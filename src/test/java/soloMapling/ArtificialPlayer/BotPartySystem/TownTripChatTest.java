package soloMapling.ArtificialPlayer.BotPartySystem;

import org.gms.client.Character;
import org.gms.net.packet.Packet;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.World;
import org.gms.server.maps.MapleMap;
import org.gms.util.PacketCreator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import soloMapling.ArtificialPlayer.BotDialogueHandler;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TownTripChatTest {
    private static final int TOWN = 100000000;
    private static final int FIELD = 100020000;
    private final Character bot = mock(Character.class);
    private final Character teammate = mock(Character.class);
    private final MapleMap field = mock(MapleMap.class);
    private final Party party = mock(Party.class);
    private final World world = mock(World.class);

    @BeforeAll
    static void stubHost() throws Exception {
        BotPartyQueueTest.stubHostEnvironment();
    }

    @BeforeEach
    void setUp() {
        when(field.getId()).thenReturn(FIELD);
        when(bot.getName()).thenReturn("Grinder");
        when(bot.getMap()).thenReturn(field);
        when(bot.getParty()).thenReturn(party);
        when(bot.getWorldServer()).thenReturn(world);
        when(teammate.getMap()).thenReturn(field);
        when(teammate.getParty()).thenReturn(party);
    }

    @Test
    void requiresAnActualDepartureAndALocalHumanTeammate() {
        Character passerby = mock(Character.class);
        when(passerby.getMap()).thenReturn(field);
        try (var movement = mockStatic(GCMovement.class)) {
            when(field.getRealPlayers()).thenReturn(List.of(teammate));
            assertFalse(BotPartyLogic.announceTownTrip(bot, TOWN));
            movement.when(() -> GCMovement.isGrinding(bot)).thenReturn(true);
            assertFalse(BotPartyLogic.announceTownTrip(bot, FIELD));
            when(field.getRealPlayers()).thenReturn(List.of(passerby));
            assertFalse(BotPartyLogic.announceTownTrip(bot, TOWN));
            // The teammate switched channels after the map's player snapshot.
            MapleMap otherChannel = mock(MapleMap.class);
            when(otherChannel.getId()).thenReturn(FIELD);
            when(teammate.getMap()).thenReturn(otherChannel);
            when(field.getRealPlayers()).thenReturn(List.of(teammate));
            assertFalse(BotPartyLogic.announceTownTrip(bot, TOWN));
        }
        verifyNoInteractions(world);
        verify(field, never()).broadcastMessage(any(Packet.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en-US"})
    void multipleTeammatesHearOneMatchingLinePerChannelAndTrip(String language) {
        Character second = mock(Character.class);
        when(second.getMap()).thenReturn(field);
        when(second.getParty()).thenReturn(party);
        when(field.getRealPlayers()).thenReturn(List.of(teammate, second));
        String previous = SoloMaplingLanguageConfig.languageTag();
        try (var movement = mockStatic(GCMovement.class)) {
            movement.when(() -> GCMovement.isGrinding(bot)).thenReturn(true);
            SoloMaplingLanguageConfig.setLanguageTag(language);
            BotDialogueHandler.invalidateDialogueNodes();
            for (int i = 0; i < 50; i++) {
                assertTrue(BotPartyLogic.announceTownTrip(bot, TOWN));
            }
        } finally {
            SoloMaplingLanguageConfig.setLanguageTag(previous);
        }
        var lines = ArgumentCaptor.forClass(String.class);
        var packets = ArgumentCaptor.forClass(Packet.class);
        verify(world, times(50)).partyChat(eq(party), lines.capture(), eq("Grinder"));
        verify(field, times(50)).broadcastMessage(packets.capture());
        List<String> partyLines = lines.getAllValues();
        List<Packet> mapPackets = packets.getAllValues();
        assertEquals(50, new HashSet<>(partyLines).size());
        for (int i = 0; i < partyLines.size(); i++) {
            String line = partyLines.get(i);
            assertArrayEquals(PacketCreator.getChatText(bot.getId(), line, false, 0).getBytes(),
                    mapPackets.get(i).getBytes());
        }
    }
}
