package es.urjc.etsii.grafo.restcontroller;

import es.urjc.etsii.grafo.monitoring.MonitorModeState;
import es.urjc.etsii.grafo.services.ToolService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Set;
import java.util.UUID;

/** Local-only tools workspace. A solver, tuning worker or AutoLLM controller cannot accept tool launches. */
@RestController
@ConditionalOnProperty(name = "tools")
@CrossOrigin(origins = "http://localhost:4200")
@RequestMapping("/api/tools")
public class ToolsController {
    private final ToolService tools;
    private final MonitorModeState mode;

    public ToolsController(ToolService tools, MonitorModeState mode) {
        this.tools = tools;
        this.mode = mode;
    }

    @ModelAttribute
    void requireLocalWorkspace(HttpServletRequest request) throws IOException {
        if (mode.mode() != MonitorModeState.Mode.TOOLS ||
                !Set.of("localhost", "127.0.0.1", "[::1]", "::1").contains(request.getServerName()) ||
                !InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Launch --tools and connect through localhost");
        }
    }

    public record Workspace(ToolService.Options options, ToolService.Job job) {}

    @GetMapping public Workspace workspace() throws IOException {
        return new Workspace(tools.options(), tools.status());
    }

    @PostMapping(value = "/jobs", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ToolService.Job start(@RequestBody ToolService.Request request) throws IOException {
        return tools.start(request);
    }

    @PostMapping(value = "/jobs/{id}/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Workspace cancel(@PathVariable UUID id) throws IOException {
        tools.cancel(id);
        return workspace();
    }

    @GetMapping("/jobs/{id}/artifacts/{artifact}")
    public ResponseEntity<FileSystemResource> artifact(@PathVariable UUID id, @PathVariable String artifact) {
        var path = tools.artifact(id, artifact);
        if (path == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(path.getFileName().toString()).build().toString())
                .body(new FileSystemResource(path));
    }

    @GetMapping("/jobs/{id}/charts/{group}/{component}")
    public ResponseEntity<FileSystemResource> charts(@PathVariable UUID id, @PathVariable int group,
                                                    @PathVariable int component) throws IOException {
        var path = tools.charts(id, group, component);
        if (path == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(new FileSystemResource(path));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalid(IllegalArgumentException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail busy(IllegalStateException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, error.getMessage());
    }
}
