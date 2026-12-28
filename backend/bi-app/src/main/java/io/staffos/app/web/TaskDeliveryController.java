package io.staffos.app.web;

import io.staffos.app.diagnostics.TaskDelivery;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TaskDeliveryController {
    private final TaskDelivery delivery;

    public TaskDeliveryController(TaskDelivery delivery) {
        this.delivery = delivery;
    }

    @GetMapping("/api/v1/diagnostics/delivery")
    @Audited(value = "diagnostics.delivery", async = true)
    public TaskDelivery.DeliverySummary deliveryStatus(
            @RequestParam(defaultValue = "24") int hours) {
        return delivery.read(CurrentScope.get(), hours);
    }
}
