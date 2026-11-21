package com.yt.ai.as2;

/** Only execution intent; partner policy still decides endpoint, shape and enabled gates. */
enum OrderDispatchIntent {
    AUTOMATIC_SINGLE, MANUAL_SINGLE, MANUAL_BATCH
}
