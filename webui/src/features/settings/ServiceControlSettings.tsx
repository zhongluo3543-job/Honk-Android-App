import {useState} from 'react';
import type {ServiceControlRule, ServiceControlSettings} from '../../api/serviceControl';
import {useServiceControl} from '../../store';
import {useT} from '../../i18n';
import {Button, Card, ErrorMessage, Switch, TextField, Toolbar, Light} from '../../ui/ui';
import {settingsCard} from './nav';

const card = settingsCard('serviceControl');
const ruleKeys = ['connectStart', 'connectStop', 'disconnectStart', 'disconnectStop'] as const;
type RuleKey = (typeof ruleKeys)[number];

function cloneSettings(value: ServiceControlSettings): ServiceControlSettings {
  return {
    ...value,
    schedule: {...value.schedule},
    wifi: {
      ...value.wifi,
      connectStart: {...value.wifi.connectStart, ssids: [...value.wifi.connectStart.ssids], bssids: [...value.wifi.connectStart.bssids]},
      connectStop: {...value.wifi.connectStop, ssids: [...value.wifi.connectStop.ssids], bssids: [...value.wifi.connectStop.bssids]},
      disconnectStart: {...value.wifi.disconnectStart, ssids: [...value.wifi.disconnectStart.ssids], bssids: [...value.wifi.disconnectStart.bssids]},
      disconnectStop: {...value.wifi.disconnectStop, ssids: [...value.wifi.disconnectStop.ssids], bssids: [...value.wifi.disconnectStop.bssids]}
    },
    keyguard: {...value.keyguard}
  };
}

function listText(values: string[]) {
  return values.join(', ');
}
function parseList(value: string) {
  return [
    ...new Set(
      value
        .split(/[\n,]/)
        .map(item => item.trim())
        .filter(Boolean)
    )
  ];
}

export function ServiceControlSettingsCard() {
  const t = useT();
  const model = useServiceControl();
  const [draft, setDraft] = useState<ServiceControlSettings | null>(null);
  const baseline = model.settings;
  const current = draft ?? (baseline ? cloneSettings(baseline) : null);
  const update = (change: (current: ServiceControlSettings) => ServiceControlSettings) => {
    const value = draft ?? (baseline ? cloneSettings(baseline) : null);
    if (value) setDraft(change(value));
  };
  const updateRule = (key: RuleKey, change: (rule: ServiceControlRule) => ServiceControlRule) =>
    update(value => ({...value, wifi: {...value.wifi, [key]: change(value.wifi[key])}}));
  const dirty = !!draft && !!baseline && JSON.stringify(draft) !== JSON.stringify(baseline);
  const save = () => {
    if (draft && dirty && !model.busy)
      void model
        .save(draft)
        .then(() => setDraft(null))
        .catch(() => {});
  };
  const ruleTitle = (key: RuleKey) =>
    t(
      key === 'connectStart'
        ? 'settings.serviceControlConnectStart'
        : key === 'connectStop'
          ? 'settings.serviceControlConnectStop'
          : key === 'disconnectStart'
            ? 'settings.serviceControlDisconnectStart'
            : 'settings.serviceControlDisconnectStop'
    );
  return (
    <Card level={2} title={t(card.titleKey)} titleId={card.headingId}>
      <ErrorMessage error={model.error} onRetry={model.retry} />
      {model.loading && !current && <span className="rp-label">{t('settings.serviceControlLoading')}</span>}
      {model.status && (
        <div className="rp-ops-group">
          <span className="rp-label">{t('settings.serviceControlStatus')}</span>
          <div className="rp-cluster">
            <Light tone={model.status.honkCoreRunning ? 'ok' : 'neutral'}>
              {model.status.honkCoreRunning ? t('settings.serviceControlRunning') : t('settings.serviceControlStopped')}
            </Light>
            <span className="rp-label">
              {t('settings.serviceControlSupervisor')}: {model.status.serviceControlEnabled ? t('settings.serviceControlOn') : t('settings.serviceControlOff')}
            </span>
          </div>
        </div>
      )}
      {current && (
        <>
          <div className="rp-ops-group" data-setting="serviceControlEnabled">
            <span className="rp-label">{t('settings.serviceControlEnabled')}</span>
            <Switch
              aria-label={t('settings.serviceControlEnabled')}
              isSelected={current.enabled}
              isDisabled={model.busy}
              onChange={enabled => update(current => ({...current, enabled}))}
            />
          </div>
          <div className="rp-ops-group" data-setting="serviceControlSchedule">
            <span className="rp-label">{t('settings.serviceControlSchedule')}</span>
            <Switch
              aria-label={t('settings.serviceControlSchedule')}
              isSelected={current.schedule.enabled}
              isDisabled={model.busy || !current.enabled}
              onChange={enabled => update(current => ({...current, schedule: {...current.schedule, enabled}}))}
            />
            <Toolbar className="top rp-fieldgrid">
              <TextField
                label={t('settings.serviceControlStartCron')}
                value={current.schedule.startCron}
                onChange={startCron => update(current => ({...current, schedule: {...current.schedule, startCron}}))}
                isDisabled={model.busy || !current.enabled || !current.schedule.enabled}
              />
              <TextField
                label={t('settings.serviceControlStopCron')}
                value={current.schedule.stopCron}
                onChange={stopCron => update(current => ({...current, schedule: {...current.schedule, stopCron}}))}
                isDisabled={model.busy || !current.enabled || !current.schedule.enabled}
              />
            </Toolbar>
          </div>
          <div className="rp-ops-group" data-setting="serviceControlWifi">
            <span className="rp-label">{t('settings.serviceControlWifi')}</span>
            <Switch
              aria-label={t('settings.serviceControlWifi')}
              isSelected={current.wifi.enabled}
              isDisabled={model.busy || !current.enabled}
              onChange={enabled => update(current => ({...current, wifi: {...current.wifi, enabled}}))}
            />
            {ruleKeys.map(key => (
              <div key={key} className="rp-ops-group">
                <span className="rp-label">{ruleTitle(key)}</span>
                <Switch
                  aria-label={ruleTitle(key)}
                  isSelected={current.wifi[key].enabled}
                  isDisabled={model.busy || !current.enabled || !current.wifi.enabled}
                  onChange={enabled => updateRule(key, rule => ({...rule, enabled}))}
                />
                <Toolbar className="top rp-fieldgrid">
                  <TextField
                    label={t('settings.serviceControlSsids')}
                    description={t('settings.serviceControlListHelp')}
                    value={listText(current.wifi[key].ssids)}
                    isDisabled={model.busy || !current.enabled || !current.wifi.enabled || !current.wifi[key].enabled}
                    onChange={value => updateRule(key, rule => ({...rule, ssids: parseList(value)}))}
                  />
                  <TextField
                    label={t('settings.serviceControlBssids')}
                    value={listText(current.wifi[key].bssids)}
                    isDisabled={model.busy || !current.enabled || !current.wifi.enabled || !current.wifi[key].enabled}
                    onChange={value => updateRule(key, rule => ({...rule, bssids: parseList(value)}))}
                  />
                </Toolbar>
              </div>
            ))}
          </div>
          <div className="rp-ops-group" data-setting="serviceControlKeyguard">
            <span className="rp-label">{t('settings.serviceControlKeyguard')}</span>
            <Switch
              aria-label={t('settings.serviceControlKeyguard')}
              isSelected={current.keyguard.enabled}
              isDisabled={model.busy || !current.enabled}
              onChange={enabled => update(current => ({...current, keyguard: {...current.keyguard, enabled}}))}
            />
            {(
              [
                ['lockStart', 'settings.serviceControlLockStart'],
                ['lockStop', 'settings.serviceControlLockStop'],
                ['unlockStart', 'settings.serviceControlUnlockStart'],
                ['unlockStop', 'settings.serviceControlUnlockStop']
              ] as const
            ).map(([key, label]) => (
              <div key={key} className="rp-cluster">
                <span className="rp-label">{t(label)}</span>
                <Switch
                  aria-label={t(label)}
                  isSelected={current.keyguard[key]}
                  isDisabled={model.busy || !current.enabled || !current.keyguard.enabled}
                  onChange={enabled => update(current => ({...current, keyguard: {...current.keyguard, [key]: enabled}}))}
                />
              </div>
            ))}
          </div>
          <Toolbar>
            <Button accent isPending={model.busy} isDisabled={!dirty || model.busy} onPress={save}>
              {t('settings.apply')}
            </Button>
            {dirty && (
              <Button isDisabled={model.busy} onPress={() => setDraft(null)}>
                {t('config.discard')}
              </Button>
            )}
          </Toolbar>
          <span className="rp-label">{t('settings.serviceControlNote')}</span>
        </>
      )}
    </Card>
  );
}
