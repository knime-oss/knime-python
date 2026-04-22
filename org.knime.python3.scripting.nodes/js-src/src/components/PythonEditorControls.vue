<script setup lang="ts">
import { computed } from "vue";

import { KdsButton } from "@knime/kds-components";
import { editor } from "@knime/scripting-editor";

import { useExecutableSelectionStore, useSessionStatusStore } from "@/store";
import { pythonScriptingService } from "../python-scripting-service";

const mainEditorState = editor.useMainCodeEditorStore();
const hasSelection = computed(
  () => mainEditorState.value?.selection.value !== "",
);

const sessionStatus = useSessionStatusStore();

const runningSelected = computed(
  () => sessionStatus.status === "RUNNING_SELECTED",
);
const runningAll = computed(() => sessionStatus.status === "RUNNING_ALL");
const executableSelection = useExecutableSelectionStore();

const runButtonClicked = (runningAllOrSelected: "runAll" | "runSelected") => {
  if (runningAll.value || runningSelected.value) {
    // NB: The service will change the session status and handle errors
    pythonScriptingService.killInteractivePythonSession();
  } else if (runningAllOrSelected === "runAll") {
    pythonScriptingService.runScript();
  } else {
    pythonScriptingService.runSelectedLines();
  }
};
</script>

<template>
  <div class="editor-controls">
    <KdsButton
      :disabled="
        runningSelected
          ? false
          : !sessionStatus.isRunningSupported ||
            runningAll ||
            executableSelection.isMissing ||
            !hasSelection
      "
      :leading-icon="runningSelected ? 'x-close' : 'execute'"
      :label="runningSelected ? 'Cancel' : 'Run selected lines'"
      :title="
        runningSelected
          ? 'Cancel execution'
          : 'Run selected lines (Ctrl+Shift+Enter)'
      "
      variant="outlined"
      size="medium"
      class="run-selected-button"
      @click="runButtonClicked('runSelected')"
    />
    <KdsButton
      :disabled="
        runningAll
          ? false
          : !sessionStatus.isRunningSupported ||
            runningSelected ||
            executableSelection.isMissing
      "
      :leading-icon="runningAll ? 'x-close' : 'execute'"
      :label="runningAll ? 'Cancel' : 'Run all'"
      :title="runningAll ? 'Cancel execution' : 'Run all (Shift+Enter)'"
      variant="filled"
      size="medium"
      class="run-all-button"
      @click="runButtonClicked('runAll')"
    />
  </div>
</template>

<style scoped lang="postcss">
.editor-controls {
  display: flex;
  gap: var(--kds-spacing-container-0-5x);
}
</style>
