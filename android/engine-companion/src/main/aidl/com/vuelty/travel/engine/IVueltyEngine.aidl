package com.vuelty.travel.engine;

// Handshake only: no model operation is exposed in protocol 1.
interface IVueltyEngine {
    int getProtocolVersion();
}
