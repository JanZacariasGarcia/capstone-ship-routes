package ie.capstone.shiproutes.gfw;

/** A failed call to Global Fishing Watch, with a message fit to show the user. */
public class GfwException extends RuntimeException {

    private final int status;

    public GfwException(int status, String message) {
        super(message);
        this.status = status;
    }

    public GfwException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
    }

    /** HTTP status from GFW, or 0 when no response came back. */
    public int status() {
        return status;
    }
}
