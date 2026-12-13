package dev.voicewarden.core.audio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SpeechScoreTest {
    @Test
    void countsInsertionsDeletionsAndSubstitutions() {
        String[] words = {"one", "two", "three"};
        assertEquals(0, SpeechScore.distance(words, words));
        assertEquals(3, SpeechScore.distance(words, new String[0]));
        assertEquals(3, SpeechScore.distance(new String[0], words));
        assertEquals(2, SpeechScore.distance(words, new String[]{"two", "four"}));
    }

    @Test
    void separatesRuleErrorsFromWordErrorsAndExcludesDroppedAudioFromLatency() {
        SpeechScore score = new SpeechScore();
        score.add("That's Dick", "Thats Dick!", false, true, 1, 100);
        score.add("shit", "", true, false, 0, 0);
        score.add("", "yeah", false, false, 1, 200);
        assertEquals("3\t3\t1\t33.33\t1\t1\t1/2\t1/1\t100\t200", score.summary());
    }
}
