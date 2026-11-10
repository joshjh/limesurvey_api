package org.limesurvey.client;

import java.io.IOException;

/** An HTTP, JSON-RPC or LimeSurvey API error. */
public class LimeSurveyException extends IOException {
    private final String errorCode;

    public LimeSurveyException(String message) {
        this(message, (String) null);
    }

    public LimeSurveyException(String message, String errorCode) {
        super(message);
        this.errorCode = errorCode;
    }

    public LimeSurveyException(String message, Throwable cause) {
        super(message, cause);
        this.errorCode = null;
    }

    /** The LimeSurvey error_code (for example ERR_NO_DATA), or null if none was returned. */
    public String getErrorCode() {
        return errorCode;
    }
}
