package com.warehouseos.execution;

import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping(ExecutionData.ROOT)
class ExecutionTaskController {
    private final ExecutionTasks tasks;

    ExecutionTaskController(ExecutionTasks tasks) {
        this.tasks = tasks;
    }

    @PostMapping("/tasks/{id}/assign")
    ResponseEntity<Map<String, Object>> assign(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version,
            @Valid @RequestBody ExecutionTasks.Assignment input) {
        return response(tasks.assign(tenant, warehouse, id, version, input));
    }

    @PostMapping("/tasks/{id}/{action:claim|start|hold|resume}")
    ResponseEntity<Map<String, Object>> act(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @PathVariable String action, @RequestHeader(value="If-Match", required=false) String version) {
        return response(tasks.act(tenant, warehouse, id, version, action));
    }

    @PostMapping("/tasks/{id}/exception")
    ResponseEntity<Map<String, Object>> exception(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @PathVariable @Positive long id, @RequestHeader(value="If-Match", required=false) String version,
            @Valid @RequestBody ExecutionTasks.Incident input) {
        return response(tasks.exception(tenant, warehouse, id, version, input));
    }

    @PostMapping("/groups")
    Map<String, Object> group(@PathVariable @Positive long tenant, @PathVariable @Positive long warehouse,
            @Valid @RequestBody ExecutionTasks.Group input) {
        return tasks.group(tenant, warehouse, input);
    }

    static ResponseEntity<Map<String, Object>> response(Map<String, Object> row) {
        var response = ResponseEntity.ok();
        if (row.get("version") != null) response.eTag(row.get("version").toString());
        return response.body(row);
    }
}
