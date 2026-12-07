package com.deltaproto.deltagerber.dfm;

/**
 * What a board's vias in pad mean for the via process, in three answers rather than one boolean.
 *
 * <p>{@link ViaInPadResult#requiresFilledAndCapped()} turns true on a single non-thermal pad, and a
 * stray via in a passive's land is a different finding from a BGA fanned out through its ball
 * lands. {@link #FILL} is kept for the second: an array of identical small lands with a via in each
 * (see {@link ViaInPadPolicy#isFillLandArray}). Every other board with a non-thermal pad is a
 * {@link #REVIEW} — put to a person rather than priced as a filled-and-capped process.
 */
public enum ViaInPadVerdict {

    /** No pad needs its vias filled: none has a hole, or every one that has is thermal. */
    NO_FILL,

    /** Some pad with a hole is not thermal, but there is no array of small lands — look before quoting. */
    REVIEW,

    /** An array of small lands with a via in each: filled and capped vias (IPC-4761 Type VII). */
    FILL
}
