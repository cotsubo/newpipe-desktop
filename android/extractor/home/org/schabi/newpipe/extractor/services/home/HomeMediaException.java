package org.schabi.newpipe.extractor.services.home;

import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;

/**
 * Something the person can fix (sign in, turn on Tailscale, …), with a message saying how.
 * NewPipe Sync shows the message as it is, without a "Report" button.
 */
public class HomeMediaException extends ContentNotAvailableException {
    public HomeMediaException(final String message) {
        super(message);
    }
}
