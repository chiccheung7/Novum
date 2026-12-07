package com.novum.tv.data.settings

/** Media3 是唯一播放引擎；旧 player_engine 设置不再读取。 */

/** 全局设置与播放抽屉共用的单次快进/快退步长，单位秒。 */
val SEEK_STEP_STEPS: List<Int> = listOf(5, 10, 15, 30, 60)
const val DEFAULT_SEEK_STEP_SECONDS = 10
const val MIN_SEEK_STEP_SECONDS = 3
const val MAX_SEEK_STEP_SECONDS = 60

/** 兼容旧版自定义秒数，同时保证毫秒换算和长按加速始终有界。 */
fun Int.clampedSeekStepSeconds(): Int = coerceIn(MIN_SEEK_STEP_SECONDS, MAX_SEEK_STEP_SECONDS)
