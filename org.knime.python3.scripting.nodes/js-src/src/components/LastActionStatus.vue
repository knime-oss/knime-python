<script setup lang="ts">
import { computed } from "vue";

import { KdsLiveStatus } from "@knime/kds-components";
import type { KdsLiveStatusStatus } from "@knime/kds-components";

import { useSessionStatusStore } from "@/store";
import type { LastActionStatus } from "@/store";

const sessionStatus = useSessionStatusStore();

type StatusDisplay = { text: string; status: KdsLiveStatusStatus };

const runningState: StatusDisplay = { text: "Running...", status: "green" };
const errorState: StatusDisplay = { text: "Execution failed", status: "red" };

const lastActionStatusMap: Record<LastActionStatus, StatusDisplay> = {
  SUCCESS: { text: "Execution successful", status: "green" },
  CANCELLED: { text: "Execution cancelled", status: "red" },
  KNIME_ERROR: errorState,
  FATAL_ERROR: errorState,
  EXECUTION_ERROR: errorState,
  RESET_FAILED: errorState,
  RESET: { text: "Values reset successfully", status: "green" },
};

const executionStatusText = computed((): StatusDisplay | null => {
  if (sessionStatus.status.includes("RUNNING")) {
    return runningState;
  }
  const lastExecutionResult = sessionStatus.lastActionResult;
  if (lastExecutionResult) {
    return lastActionStatusMap[lastExecutionResult];
  }
  return null;
});
</script>

<template>
  <KdsLiveStatus
    v-if="executionStatusText"
    :label="executionStatusText.text"
    size="large"
    :status="executionStatusText.status"
  />
</template>
