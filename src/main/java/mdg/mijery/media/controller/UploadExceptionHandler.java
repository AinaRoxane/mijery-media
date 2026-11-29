package mdg.mijery.media.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;

/**
 * Answers servlet-level multipart rejections with the same JSON shape
 * {@link AssetController} uses.
 *
 * <p>Without this, Spring replies 413 with an empty body, which reaches callers as
 * {@code 413 : [no body]} and says nothing about which limit was exceeded.
 */
@RestControllerAdvice
public class UploadExceptionHandler {

    private final long maxUploadBytes;

    public UploadExceptionHandler(@Value("${mijery.media.max-upload-bytes}") long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("success", false, "message",
                        "File too large. Maximum " + (maxUploadBytes / (1024 * 1024)) + " MB allowed."));
    }
}
