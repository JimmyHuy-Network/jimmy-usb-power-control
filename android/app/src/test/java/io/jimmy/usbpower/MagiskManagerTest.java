package io.jimmy.usbpower;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class MagiskManagerTest {
    @Test public void detectionDistinguishesLegacyManualAndMissingManager() {
        assertEquals(MagiskManager.GrantFlow.UNKNOWN, MagiskManager.grantFlow(0));
        assertEquals(MagiskManager.GrantFlow.LEGACY, MagiskManager.grantFlow(31000));
        assertEquals(MagiskManager.GrantFlow.MANUAL, MagiskManager.grantFlow(31100));
        assertEquals(MagiskManager.GrantFlow.MANUAL, MagiskManager.grantFlow(32000));
    }

    @Test public void onlyManualManagerDenialOffersExplicitManagerNavigation() {
        assertTrue(MagiskManager.offerManualGrant(MagiskManager.GrantFlow.MANUAL, RootClient.Problem.ROOT));
        assertFalse(MagiskManager.offerManualGrant(MagiskManager.GrantFlow.LEGACY, RootClient.Problem.ROOT));
        assertFalse(MagiskManager.offerManualGrant(MagiskManager.GrantFlow.UNKNOWN, RootClient.Problem.ROOT));
        assertFalse(MagiskManager.offerManualGrant(MagiskManager.GrantFlow.MANUAL, RootClient.Problem.TIMEOUT));
        assertFalse(MagiskManager.offerManualGrant(MagiskManager.GrantFlow.MANUAL, RootClient.Problem.NO_SU));
    }
}
