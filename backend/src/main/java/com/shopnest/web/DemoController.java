package com.shopnest.web;

import com.shopnest.auth.SessionService.Session;
import com.shopnest.common.Ids;
import com.shopnest.order.CommerceEvents;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Plays the warehouse, carrier and bank in a demo. Exists only when the "demo" profile is on. */
@RestController
@Profile("api & demo")
class DemoController {
    private final CommerceEvents events;

    DemoController(CommerceEvents events) {
        this.events = events;
    }

    record DemoEvent(@NotNull @Pattern(regexp = "SN-[0-9]{5}") String orderId, @NotNull @Pattern(regexp = "[A-Z_]{3,40}") String kind,
                     @Pattern(regexp = "[a-z0-9-]{1,20}") String unit) {}

    @PostMapping("/api/staff/demo/commerce-event")
    Map<String, String> send(@RequestAttribute(AuthFilter.SESSION) Session session, @Valid @RequestBody DemoEvent body) {
        StaffController.role(session, "OPS");
        long next = events.nextSequence(body.orderId()).orElseThrow(() -> new ApiException(404, "UNKNOWN_ORDER"));
        return Map.of("result", events.apply(new CommerceEvents.Event("demo", Ids.next("D"), body.orderId(), next, body.kind(), body.unit())));
    }
}
