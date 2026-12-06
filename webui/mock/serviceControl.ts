import type {ServiceControlSettings, ServiceControlStatus} from '../src/api/serviceControl';

const initial: ServiceControlSettings = {
  enabled: false,
  schedule: {enabled: false, startCron: '', stopCron: ''},
  wifi: {
    enabled: false,
    connectStart: {enabled: false, ssids: [], bssids: []},
    connectStop: {enabled: false, ssids: [], bssids: []},
    disconnectStart: {enabled: false, ssids: [], bssids: []},
    disconnectStop: {enabled: false, ssids: [], bssids: []}
  },
  keyguard: {enabled: false, lockStart: false, lockStop: false, unlockStart: false, unlockStop: false}
};

export function createServiceControl() {
  let settings = JSON.parse(JSON.stringify(initial)) as ServiceControlSettings;
  const status = (): ServiceControlStatus => ({
    ok: true,
    serviceControlEnabled: settings.enabled,
    honkCoreRunning: true,
    wifiRulesEnabled: settings.wifi.enabled,
    scheduleEnabled: settings.schedule.enabled,
    keyguardEnabled: settings.keyguard.enabled,
    raw: 'demo backend'
  });
  return {
    api: {
      serviceControlSettings: async () => JSON.parse(JSON.stringify(settings)) as ServiceControlSettings,
      putServiceControlSettings: async (value: ServiceControlSettings) => {
        settings = JSON.parse(JSON.stringify(value)) as ServiceControlSettings;
      },
      serviceControlStatus: async () => status(),
      postServiceControlEvent: async () => undefined
    }
  };
}
