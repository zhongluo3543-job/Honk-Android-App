import {useCallback} from 'react';
import {getApi} from '../api/index';
import type {ServiceControlEvent, ServiceControlSettings, ServiceControlStatus} from '../api/serviceControl';
import {poll} from './cadence';
import {useAction} from './action';
import {useResource} from './resource';

export function useServiceControl(enabled = true) {
  const api = getApi();
  const settings = useResource<ServiceControlSettings>({
    key: ['serviceControlSettings'],
    every: 0,
    fetch: signal => api.serviceControlSettings(signal)
  }, {enabled});
  const status = useResource<ServiceControlStatus>({
    key: ['serviceControlStatus'],
    every: poll.background,
    fetch: signal => api.serviceControlStatus(signal)
  }, {enabled});
  const action = useAction<'save' | 'event'>({rethrow: true});
  const save = useCallback((value: ServiceControlSettings) => action.run('save', async signal => {
    await api.putServiceControlSettings(value, signal);
    await Promise.all([settings.refetch(), status.refetch()]);
  }), [api, action.run, settings.refetch, status.refetch]);
  const dispatch = useCallback((event: ServiceControlEvent) => action.run('event', async signal => {
    await api.postServiceControlEvent(event, signal);
    await status.refetch();
  }), [api, action.run, status.refetch]);
  return {
    settings: settings.data,
    status: status.data,
    loading: settings.loading || status.loading,
    error: settings.error ?? status.error ?? action.error,
    retry: () => {
      settings.refetch();
      status.refetch();
    },
    busy: action.busy !== null,
    save,
    dispatch
  };
}
