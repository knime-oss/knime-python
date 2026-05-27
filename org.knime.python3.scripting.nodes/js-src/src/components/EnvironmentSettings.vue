<script setup lang="ts">
import { type Ref, computed, onMounted, onUnmounted, ref, watch } from "vue";

import {
  KdsDropdown,
  KdsNavigation,
  type KdsNavigationItem,
  KdsRadioButtonGroup,
} from "@knime/kds-components";
import { getSettingsService } from "@knime/scripting-editor";

import {
  getPythonInitialData,
  pythonScriptingService,
} from "@/python-scripting-service";
import {
  setSelectedExecutable,
  useExecutableSelectionStore,
  useExecutableSettingStore,
} from "@/store";
import type { ExecutableOption } from "@/types/common";

const emit = defineEmits<{
  (e: "back"): void;
}>();

const executableSelection = useExecutableSelectionStore();
const hasPythonEnvironmentPort =
  getPythonInitialData().hasPythonEnvironmentPort ?? false;
const selectedEnv: Ref<"default" | "conda" | "port"> = ref(
  hasPythonEnvironmentPort
    ? "port"
    : executableSelection.id === ""
      ? "default"
      : "conda",
);
const selectedExecutableOption = ref("");
const dropDownOptions: Ref<
  { id: string; text: string; type: string }[] | null
> = ref(null);

const hasDropDownOptions = computed(() => {
  return dropDownOptions.value !== null && dropDownOptions.value.length > 0;
});

const isMissingVarSelected = computed(() => {
  return (
    dropDownOptions.value?.find(
      ({ id }) => id === selectedExecutableOption.value,
    )?.type === "MISSING_VAR"
  );
});

let executableOptions: ExecutableOption[];

const getExecutableById = (executableId: string): ExecutableOption | null => {
  return executableOptions?.find(({ id }) => id === executableId) ?? null;
};

onMounted(() => {
  executableOptions = getPythonInitialData().executableOptionsList;

  dropDownOptions.value = executableOptions
    .map((executableOption: ExecutableOption) => ({
      id: executableOption.id,
      text: executableOption.id,
      type: executableOption.type,
    }))
    .filter(({ id }) => id !== "");

  if (executableSelection.id !== "") {
    selectedExecutableOption.value = executableSelection.id;
  } else if (hasDropDownOptions.value) {
    selectedExecutableOption.value = dropDownOptions.value[0].id;
  }

  // Set the settings store to the initially selected flow variable.
  // When a Python Environment Port is attached, the port forces the executable at
  // runtime and the radio group is read-only — do NOT register or touch the setting
  // here so the user's previously persisted choice is preserved if the port is later
  // disconnected.
  if (hasPythonEnvironmentPort) {
    return;
  }
  const executableSettingState = useExecutableSettingStore();
  if (executableSettingState.value === null) {
    const register = getSettingsService().registerSettings("model");
    const environmentSettingState = register({ initialValue: "" });
    if (executableSelection.id === "") {
      executableSettingState.value =
        environmentSettingState.addControllingFlowVariable(null);
    } else {
      executableSettingState.value =
        environmentSettingState.addControllingFlowVariable(
          executableSelection.id,
        );
    }
  }
});

// Note that the Ok button will not trigger this function
onUnmounted(() => {
  // Mirror the onMounted guard: when the PEP port is attached the dialog is
  // read-only, so unmount must not propagate any selection change either.
  if (hasPythonEnvironmentPort) {
    return;
  }
  if (
    executableSelection.livePrefValue !== null && // if something is set
    executableSelection.id !== executableSelection.livePrefValue // and it differs from the old setting
  ) {
    // Update the selected executable in the store
    setSelectedExecutable({
      id: executableSelection.livePrefValue,
      isMissing: false,
      livePrefValue: null,
    });

    // Notify the backend that the executable selection has changed
    pythonScriptingService.updateExecutableSelection(executableSelection.id);

    // Print a message about the changed executable to the console
    const executable = getExecutableById(executableSelection.id);
    if (executable) {
      pythonScriptingService.sendToConsole({
        text: `Changed python executable to ${executable.pythonExecutable}`,
      });
    }
  }
});

const updateLiveExecutableSelection = () => {
  // When the PEP port is attached, the dialog is read-only and the persisted
  // executable selection must remain untouched (the user's prior choice should
  // reappear after the port is disconnected).
  if (hasPythonEnvironmentPort) {
    return;
  }
  const newSelection =
    selectedEnv.value === "default"
      ? ""
      : (selectedExecutableOption.value ?? "");

  if (isMissingVarSelected.value && selectedEnv.value === "conda") {
    return;
  }
  executableSelection.livePrefValue = newSelection;

  // Update the settings store to let the parent know about the dirty state
  if (
    executableSelection.livePrefValue === "" ||
    executableSelection.livePrefValue === null
  ) {
    useExecutableSettingStore().value?.unset();
  } else {
    useExecutableSettingStore().value?.set(executableSelection.livePrefValue);
  }
};

watch(selectedEnv, updateLiveExecutableSelection);
watch(selectedExecutableOption, updateLiveExecutableSelection);

const selectedNavItem = ref("python-environment");

const settingsNavItems: KdsNavigationItem[] = [
  {
    id: "back",
    label: "Back",
    leadingIcon: "back",
    separator: true,
  },
  {
    id: "python-environment",
    label: "Python environment",
    leadingIcon: "python",
    separator: true,
  },
  {
    id: "knime-documentation",
    label: "KNIME Documentation",
    leadingIcon: "file-text",
    trailingIcon: "external-link",
    to: "https://docs.knime.com/latest/python_installation_guide/index.html#_introduction",
  },
  {
    id: "knime-python-api",
    label: "KNIME Python Script API",
    leadingIcon: "file-text",
    trailingIcon: "external-link",
    to: "https://knime-python.readthedocs.io/en/stable/script-api.html",
  },
];

watch(selectedNavItem, (newVal, oldVal) => {
  if (newVal === "back") {
    selectedNavItem.value = oldVal;
    emit("back");
  }
});
</script>

<template>
  <div class="main-content">
    <div class="panel-left">
      <KdsNavigation
        v-model="selectedNavItem"
        :items="settingsNavItems"
        ariaLabel="Settings"
      />
    </div>
    <div class="container">
      <h1 class="headline">Python Environment</h1>
      <KdsRadioButtonGroup
        v-model="selectedEnv"
        class="radio-buttons"
        alignment="vertical"
        :possible-values="[
          {
            id: 'port',
            text: 'Python Environment managed via optional port (custom environment)',
            helperText:
              'The Python environment is provided by a connected Python Environment Port. ' +
              'Connect a Python Environment Port to this node to use this option.',
            disabled: !hasPythonEnvironmentPort,
          },
          {
            id: 'default',
            text: 'Python environment selected in KNIME preferences (default environment)',
            helperText:
              'Choose this option for projects that do not require specific package versions or isolated environments, ' +
              'or if you want to use the same Python environment in all your workflows.',
            disabled: hasPythonEnvironmentPort,
          },
          {
            id: 'conda',
            text: 'Conda environment with Conda Environment Propagation Node (deprecated)',
            helperText:
              'Choose this option to use a dedicated and shareable Python environment for this node.',
            disabled: hasPythonEnvironmentPort,
          },
        ]"
      />
      <div
        v-if="selectedEnv === 'conda' && dropDownOptions !== null"
        class="flow-variable-selection"
      >
        <KdsDropdown
          v-model="selectedExecutableOption"
          class="flow-var-dropdown"
          label="Conda environment variable"
          :error="!hasDropDownOptions || isMissingVarSelected"
          :sub-text="
            !hasDropDownOptions
              ? 'Connect Conda Environment Propagation Node to Python Script Node.'
              : isMissingVarSelected
                ? 'The currently selected flow variable is not available.'
                : undefined
          "
          :disabled="!hasDropDownOptions"
          placeholder="Select variable"
          :possible-values="dropDownOptions ?? []"
        />
      </div>
    </div>
  </div>
</template>

<style scoped lang="postcss">
.main-content {
  display: flex;
  height: 100%;
}

.panel-left {
  display: flex;
  flex-direction: column;
  padding-top: var(--kds-spacing-container-0-75x);
  padding-right: var(--kds-spacing-container-0-75x);
  padding-left: var(--kds-spacing-container-0-75x);
  background-color: var(--kds-color-surface-default);
  border-right: var(--kds-border-base-subtle);
}

.container {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--kds-spacing-container-2x);
  padding: var(--kds-spacing-container-4x);
  overflow-y: auto;
  background-color: var(--kds-color-surface-default);
}

.headline {
  font: var(--kds-font-base-display-small);
  color: var(--kds-color-text-and-icon-neutral);
}

.flow-var-dropdown {
  max-width: var(--kds-dimension-component-width-25x);
}

.radio-buttons :deep(.options) {
  gap: var(--kds-spacing-container-1-5x);
}
</style>
