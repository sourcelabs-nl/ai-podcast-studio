package com.aisummarypodcast.tts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InworldScriptPostProcessorTest {

    @Test
    fun `converts double asterisks to single asterisks`() {
        val result = InworldScriptPostProcessor.process("This is **important** news.")
        assertEquals("This is *important* news.", result)
    }

    @Test
    fun `preserves single asterisks`() {
        val result = InworldScriptPostProcessor.process("This is *emphasized* text.")
        assertEquals("This is *emphasized* text.", result)
    }

    @Test
    fun `strips markdown headers`() {
        val result = InworldScriptPostProcessor.process("## Breaking News\nThe story begins here.")
        assertEquals("The story begins here.", result)
    }

    @Test
    fun `strips markdown bullet prefixes`() {
        val result = InworldScriptPostProcessor.process("- First item\n- Second item")
        assertEquals("First item\nSecond item", result)
    }

    @Test
    fun `does not strip emphasis asterisks at line start`() {
        val result = InworldScriptPostProcessor.process("*stressed word* in a sentence")
        assertEquals("*stressed word* in a sentence", result)
    }

    @Test
    fun `converts markdown links to plain text`() {
        val result = InworldScriptPostProcessor.process("Visit [Anthropic](https://anthropic.com) for more.")
        assertEquals("Visit Anthropic for more.", result)
    }

    @Test
    fun `strips emojis`() {
        val result = InworldScriptPostProcessor.process("Great news! 🎉 The update is here.")
        assertEquals("Great news! The update is here.", result)
    }

    @Test
    fun `preserves supported non-verbal tags`() {
        val result = InworldScriptPostProcessor.process("[sigh] I can't believe it.")
        assertEquals("[sigh] I can't believe it.", result)
    }

    @Test
    fun `preserves all documented sound names`() {
        val tags = listOf("[sigh]", "[laugh]", "[breathe]", "[cough]", "[clear throat]", "[yawn]")
        for (tag in tags) {
            val result = InworldScriptPostProcessor.process("Hello there $tag.")
            assertEquals("Hello there $tag.", result, "Tag $tag should be preserved")
        }
    }

    @Test
    fun `folds a plural sound name onto the documented spelling`() {
        // Episode 207 shipped [laughs] and [chuckles]. Neither is a documented name, so both became
        // steering instructions: instead of one laugh, the whole turn was read laughing, and the
        // direction was re-emitted onto every later chunk of that turn.
        assertEquals("Right, because why not [laugh].", InworldScriptPostProcessor.process("Right, because why not [laughs].", retainSteeringInstructions = true))
        assertEquals("Included, and that's why [laugh].", InworldScriptPostProcessor.process("Included, and that's why [chuckles].", retainSteeringInstructions = true))
    }

    @Test
    fun `folds every known sound name variant`() {
        val variants = mapOf(
            "laughs" to "laugh", "laughing" to "laugh", "laughter" to "laugh",
            "chuckle" to "laugh", "chuckles" to "laugh", "chuckling" to "laugh",
            "sighs" to "sigh", "sighing" to "sigh",
            "breathes" to "breathe", "breathing" to "breathe", "breath" to "breathe",
            "coughs" to "cough", "coughing" to "cough",
            "clears throat" to "clear throat", "throat clear" to "clear throat",
            "yawns" to "yawn", "yawning" to "yawn"
        )
        for ((variant, documented) in variants) {
            assertEquals(documented, InworldScriptPostProcessor.normalizeSoundName(variant), "[$variant] should fold to [$documented]")
        }
    }

    @Test
    fun `a folded sound name is a sound rather than a steering instruction`() {
        // The distinction that matters: a sound survives on every model, while an instruction is
        // stripped on the models that would read it out loud instead of acting on it.
        assertFalse(InworldScriptPostProcessor.isSteeringInstruction("laughs"))
        assertEquals("Right, because why not [laugh].", InworldScriptPostProcessor.process("Right, because why not [laughs]."))
        assertEquals("Right, because why not.", InworldScriptPostProcessor.process("[amused] Right, because why not."))
    }

    @Test
    fun `a genuine delivery direction is still an instruction`() {
        // The fold is narrow: only near-misses of the documented names, never prose.
        assertTrue(InworldScriptPostProcessor.isSteeringInstruction("warm and conversational"))
        assertEquals(null, InworldScriptPostProcessor.normalizeSoundName("warm and conversational"))
        assertEquals(null, InworldScriptPostProcessor.normalizeSoundName("light"))
    }

    @Test
    fun `rewrites the legacy underscore spelling of clear throat`() {
        assertEquals("[clear throat] Right, moving on.", InworldScriptPostProcessor.process("[clear_throat] Right, moving on."))
    }

    @Test
    fun `sound names are preserved regardless of steering support`() {
        assertEquals("[sigh] Hello.", InworldScriptPostProcessor.process("[sigh] Hello.", retainSteeringInstructions = true))
    }

    @Test
    fun `strips unsupported tags`() {
        val result = InworldScriptPostProcessor.process("[cheerfully] Welcome to the show!")
        assertEquals("Welcome to the show!", result)
    }

    @Test
    fun `strips multiple unsupported tags`() {
        val result = InworldScriptPostProcessor.process("[excitedly] Hello [seriously] and goodbye.")
        assertEquals("Hello and goodbye.", result)
    }

    @Test
    fun `retains steering instructions when the model supports them`() {
        val result = InworldScriptPostProcessor.process(
            "[warm and conversational] Welcome to the show!",
            retainSteeringInstructions = true
        )
        assertEquals("[warm and conversational] Welcome to the show!", result)
    }

    @Test
    fun `strips steering instructions when the model does not support them`() {
        val result = InworldScriptPostProcessor.process("[warm and conversational] Welcome to the show!")
        assertEquals("Welcome to the show!", result)
    }

    @Test
    fun `single-word and multi-word instructions are treated the same`() {
        val input = "[excited] Hello [say excitedly] there."
        assertEquals("Hello there.", InworldScriptPostProcessor.process(input))
        assertEquals(input, InworldScriptPostProcessor.process(input, retainSteeringInstructions = true))
    }

    @Test
    fun `reset follows the steering rule`() {
        assertEquals("Back to normal.", InworldScriptPostProcessor.process("[reset] Back to normal."))
        assertEquals(
            "[reset] Back to normal.",
            InworldScriptPostProcessor.process("[reset] Back to normal.", retainSteeringInstructions = true)
        )
    }

    @Test
    fun `non-alphabetic tags are always stripped`() {
        assertEquals("A citation marker.", InworldScriptPostProcessor.process("A citation marker.[1]"))
        assertEquals(
            "A citation marker.",
            InworldScriptPostProcessor.process("A citation marker.[1]", retainSteeringInstructions = true)
        )
    }

    @Test
    fun `stripLeadingInstruction removes a leading delivery instruction`() {
        assertEquals(
            "Picture someone sitting at home with a laptop.",
            InworldScriptPostProcessor.stripLeadingInstruction("[with quiet awe] Picture someone sitting at home with a laptop.")
        )
    }

    @Test
    fun `stripLeadingInstruction keeps instructions that are not leading`() {
        val input = "Picture this. [brightening] And then it shipped."
        assertEquals(input, InworldScriptPostProcessor.stripLeadingInstruction(input))
    }

    @Test
    fun `stripLeadingInstruction keeps a leading sound tag`() {
        val input = "[laugh] I can't believe it."
        assertEquals(input, InworldScriptPostProcessor.stripLeadingInstruction(input))
    }

    @Test
    fun `stripLeadingInstruction leaves untagged text untouched`() {
        val input = "Welcome to the show."
        assertEquals(input, InworldScriptPostProcessor.stripLeadingInstruction(input))
    }

    @Test
    fun `applies all transformations together`() {
        val input = "## Intro\n**Welcome** to the show! 🎉 [excitedly] Let's begin."
        val result = InworldScriptPostProcessor.process(input)
        assertEquals("*Welcome* to the show! Let's begin.", result)
    }

    @Test
    fun `handles empty string`() {
        assertEquals("", InworldScriptPostProcessor.process(""))
    }

    @Test
    fun `handles plain text without modifications`() {
        val input = "This is a normal sentence without any special formatting."
        assertEquals(input, InworldScriptPostProcessor.process(input))
    }

    @Test
    fun `strips star bullets but not emphasis`() {
        val result = InworldScriptPostProcessor.process("* Bullet item\n*emphasized* word")
        assertEquals("Bullet item\n*emphasized* word", result)
    }

    // --- Flattening delivery directions ---------------------------------------------------------

    @Test
    fun `a bare deadpan direction is dropped`() {
        val result = InworldScriptPostProcessor.process("[deadpan] They caught visible mistakes.", retainSteeringInstructions = true)

        assertEquals("They caught visible mistakes.", result)
    }

    @Test
    fun `episode 194's turn comes back with the cue gone and the words intact`() {
        val turn = "[deadpan] They caught visible mistakes, like a button parked in the wrong spot, " +
            "but the gains didn't survive statistical correction."

        val result = InworldScriptPostProcessor.process(turn, retainSteeringInstructions = true)

        assertEquals(
            "They caught visible mistakes, like a button parked in the wrong spot, " +
                "but the gains didn't survive statistical correction.",
            result
        )
    }

    @Test
    fun `a flattening word inside a phrase is dropped`() {
        for (cue in listOf("in a deadpan tone", "flat and bored", "monotone, almost robotic", "whispering")) {
            val result = InworldScriptPostProcessor.process("[$cue] Something happened.", retainSteeringInstructions = true)
            assertEquals("Something happened.", result, "cue [$cue] should have been dropped")
        }
    }

    @Test
    fun `expressive directions are still forwarded`() {
        for (cue in listOf(
            "warm and conversational with an easy pace", "playful", "bright and quick",
            "with quiet awe", "with barely contained glee",
        )) {
            val result = InworldScriptPostProcessor.process("[$cue] Something happened.", retainSteeringInstructions = true)
            assertEquals("[$cue] Something happened.", result, "cue [$cue] should have been kept")
        }
    }

    @Test
    fun `reset is not treated as a flattening direction`() {
        val result = InworldScriptPostProcessor.process("[reset] Back to normal.", retainSteeringInstructions = true)

        assertEquals("[reset] Back to normal.", result)
    }

    @Test
    fun `sound tags are unaffected by the suppression rule`() {
        val result = InworldScriptPostProcessor.process("[sigh] Well, fine [laugh].", retainSteeringInstructions = true)

        assertEquals("[sigh] Well, fine [laugh].", result)
    }

    @Test
    fun `a pace-reducing instruction is dropped from the script`() {
        val result = InworldScriptPostProcessor.process(
            "[measured and clear] These talks have been running since July.",
            retainSteeringInstructions = true
        )

        assertEquals("These talks have been running since July.", result)
    }

    @Test
    fun `a cue that adds energy survives`() {
        val input = "[bright and quick] Three labs, one rulebook."

        assertEquals(input, InworldScriptPostProcessor.process(input, retainSteeringInstructions = true))
    }

    @Test
    fun `degradesDelivery matches whole words only`() {
        assertTrue(InworldScriptPostProcessor.degradesDelivery("deadpan"))
        assertTrue(InworldScriptPostProcessor.degradesDelivery("in a DEADPAN tone"))
        assertTrue(InworldScriptPostProcessor.degradesDelivery("measured and clear"))
        assertTrue(InworldScriptPostProcessor.degradesDelivery("slowly and with care"))
        assertFalse(InworldScriptPostProcessor.degradesDelivery("warm and conversational"))
        assertFalse(InworldScriptPostProcessor.degradesDelivery("bright and quick"))
        // "deadpanning" is not the listed word, and a substring match would wrongly catch it.
        assertFalse(InworldScriptPostProcessor.degradesDelivery("flattered"))
        assertFalse(InworldScriptPostProcessor.degradesDelivery("shoutout energy"))
    }

    @Test
    fun `a dropped cue cannot survive into a chunk via re-emission`() {
        // Suppression happens in process, before chunking and before steering re-emission, so the
        // instruction is gone from the text the steering pass ever sees.
        val processed = InworldScriptPostProcessor.process(
            "[deadpan] First sentence. Second sentence.", retainSteeringInstructions = true
        )
        val chunks = InworldSteering.reemitInstructions(listOf(processed, "A later chunk."))

        assertTrue(chunks.none { it.contains("deadpan") }, "no chunk should carry the dropped cue")
    }

    @Test
    fun `a model without steering support still strips every direction`() {
        val result = InworldScriptPostProcessor.process("[deadpan] Words.", retainSteeringInstructions = false)

        assertEquals("Words.", result)
    }

    @Test
    fun `drops a laugh that opens a turn`() {
        // A laugh before any words sounds forced: the listener hears laughter before anything funny.
        assertEquals("Right, because why not.", InworldScriptPostProcessor.process("[laugh] Right, because why not."))
        assertEquals("Right, because why not.", InworldScriptPostProcessor.process("[laughs] Right, because why not."))
    }

    @Test
    fun `drops a laugh that opens a later sentence`() {
        assertEquals("That shipped. Anyway, next story.", InworldScriptPostProcessor.process("That shipped. [laugh] Anyway, next story."))
        assertEquals("Really? Yes.", InworldScriptPostProcessor.process("Really? [laugh] Yes."))
    }

    @Test
    fun `drops a laugh behind a leading delivery instruction but keeps the instruction`() {
        assertEquals(
            "[warm and playful] Okay, fair.",
            InworldScriptPostProcessor.process("[warm and playful] [laugh] Okay, fair.", retainSteeringInstructions = true)
        )
    }

    @Test
    fun `keeps a laugh inside a sentence or at the end of a turn`() {
        assertEquals("That is absurd [laugh], honestly.", InworldScriptPostProcessor.process("That is absurd [laugh], honestly."))
        assertEquals("That is absurd. [laugh]", InworldScriptPostProcessor.process("That is absurd. [laugh]"))
    }

    @Test
    fun `keeps other sound tags at the start of a sentence`() {
        assertEquals("[sigh] Well. [breathe] Fine.", InworldScriptPostProcessor.process("[sigh] Well. [breathe] Fine."))
    }
}
