package ao.snakewarz.bots.search.net

import ao.snakewarz.botapi.knob.BotKnob
import ao.snakewarz.botapi.registry.BotFactory

/**
 * The way `:lab` seats [BoardNetBot] with weights it read from a file.
 *
 * Research plumbing rather than a bot identity: nothing here is registered, and whatever `:lab` calls it
 * must never be kept in a replay.
 */
public object BoardNetResearch {
    public val knobs: List<BotKnob> = BoardNetBot.KNOBS

    public fun factory(weights: BoardNetWeights): BotFactory = BotFactory { setup -> BoardNetBot(setup, weights) }
}
