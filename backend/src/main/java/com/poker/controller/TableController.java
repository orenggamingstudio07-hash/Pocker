package com.poker.controller;

import com.poker.dto.CreateTableRequest;
import com.poker.dto.JoinByCodeRequest;
import com.poker.dto.JoinTableRequest;
import com.poker.dto.RoomPreviewResponse;
import com.poker.dto.TableDetailResponse;
import com.poker.dto.TableStateResponse;
import com.poker.dto.TableSummaryResponse;
import com.poker.service.FeatureFlagService;
import com.poker.service.TableService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/tables")
@Tag(name = "Tables")
@SecurityRequirement(name = "bearer-jwt")
public class TableController {

    private final TableService tableService;
    private FeatureFlagService featureFlags;

    public TableController(TableService tableService) {
        this.tableService = tableService;
    }

    @Autowired(required = false)
    public void setFeatureFlags(FeatureFlagService featureFlags) {
        this.featureFlags = featureFlags;
    }

    @GetMapping
    @Operation(summary = "List lobby tables")
    public List<TableSummaryResponse> list() {
        return tableService.listTables();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a table")
    public TableDetailResponse create(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateTableRequest request
    ) {
        if (Boolean.TRUE.equals(request.privateRoom()) && featureFlags != null) {
            featureFlags.assertCreateRoomEnabled();
        }
        return tableService.createTable(userId(jwt), request);
    }

    @PostMapping("/private")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a private room and seat the host atomically")
    public TableDetailResponse createPrivateRoom(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateTableRequest request
    ) {
        if (featureFlags != null) {
            featureFlags.assertCreateRoomEnabled();
        }
        return tableService.createPrivateRoom(userId(jwt), request);
    }

    @GetMapping("/active")
    @Operation(summary = "Get the caller's currently seated cash table, if any")
    public ResponseEntity<TableDetailResponse> active(@AuthenticationPrincipal Jwt jwt) {
        return tableService.activeTable(userId(jwt))
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/code/{code}")
    @Operation(summary = "Preview a private room by invite code without joining or debiting")
    public RoomPreviewResponse previewByCode(
            @PathVariable String code,
            @RequestParam(required = false) String variant
    ) {
        if (featureFlags != null) {
            featureFlags.assertCreateRoomEnabled();
        }
        return tableService.previewByRoomCode(code, variant);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a table")
    public TableDetailResponse get(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return tableService.getTable(id, userId(jwt));
    }

    @PostMapping("/join-by-code")
    @Operation(summary = "Join a private room by invite code")
    public TableDetailResponse joinByCode(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody JoinByCodeRequest request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId
    ) {
        if (featureFlags != null) {
            featureFlags.assertCreateRoomEnabled();
        }
        TableDetailResponse detail = tableService.joinByRoomCode(userId(jwt), request.code(), request.variant());
        if (deviceId != null && !deviceId.isBlank()) {
            tableService.claimDevice(detail.id(), userId(jwt), deviceId);
        }
        return detail;
    }

    @PostMapping("/{id}/join")
    @Operation(summary = "Join a table")
    public TableDetailResponse join(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody(required = false) JoinTableRequest request,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId
    ) {
        return tableService.joinTable(id, userId(jwt), request, deviceId);
    }

    @PostMapping("/{id}/leave")
    @Operation(summary = "Leave a table")
    public TableDetailResponse leave(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return tableService.leaveTable(id, userId(jwt));
    }

    @PostMapping("/{id}/start")
    @Operation(summary = "Start the current hand")
    public TableStateResponse start(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId
    ) {
        return tableService.startTable(id, userId(jwt), deviceId);
    }

    @PostMapping("/{id}/device")
    @Operation(summary = "Claim active device for this table")
    public void claimDevice(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader("X-Device-Id") String deviceId
    ) {
        tableService.claimDevice(id, userId(jwt), deviceId);
    }

    @PostMapping("/{id}/sit-in")
    @Operation(summary = "Return from sit-out on a cash table")
    public TableStateResponse sitIn(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId
    ) {
        return tableService.sitIn(id, userId(jwt), deviceId);
    }

    @GetMapping("/{id}/state")
    @Operation(summary = "Get sanitized table state for the current player")
    public TableStateResponse state(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Device-Id", required = false) String deviceId
    ) {
        return tableService.getState(id, userId(jwt), deviceId);
    }

    private static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
