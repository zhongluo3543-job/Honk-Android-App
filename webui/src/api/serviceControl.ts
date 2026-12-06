export type ServiceControlRule = {
  enabled: boolean;
  ssids: string[];
  bssids: string[];
};

export type ServiceControlSettings = {
  enabled: boolean;
  schedule: {
    enabled: boolean;
    startCron: string;
    stopCron: string;
  };
  wifi: {
    enabled: boolean;
    connectStart: ServiceControlRule;
    connectStop: ServiceControlRule;
    disconnectStart: ServiceControlRule;
    disconnectStop: ServiceControlRule;
  };
  keyguard: {
    enabled: boolean;
    lockStart: boolean;
    lockStop: boolean;
    unlockStart: boolean;
    unlockStop: boolean;
  };
};

export type ServiceControlStatus = {
  ok: boolean;
  serviceControlEnabled: boolean;
  honkCoreRunning: boolean;
  wifiRulesEnabled: boolean;
  scheduleEnabled: boolean;
  keyguardEnabled: boolean;
  raw: string;
};

export type ServiceControlEvent =
  | {event: 'wifi-connected'; ssid?: string; bssid?: string}
  | {event: 'wifi-disconnected' | 'device-locked' | 'device-unlocked' | 'schedule-start' | 'schedule-stop'};
