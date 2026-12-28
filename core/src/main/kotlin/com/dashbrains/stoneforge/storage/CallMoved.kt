package com.dashbrains.stoneforge.storage

/** The call had no effect here and has to go on somewhere else. */
internal sealed class CallMovedException(message: String) : RuntimeException(message, null, false, false)

/** The range does not hold a key of the call, for example because of a split. */
internal class OutsideRangeException : CallMovedException("a key lies outside the range")

/** This node gives up its replica of the range. The nodes that keep the range hold the same keys as before. */
internal class RangeLeftException : CallMovedException("this node no longer keeps the range")
