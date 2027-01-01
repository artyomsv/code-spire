import { act, renderHook } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { queryWrapper } from '../../test/queryWrapper';
import * as javaText from './javaText';
import { useRegistryForm } from './useRegistryForm';

it('looks at a typed secret before it queues the update, so that no updater has to keep the text', () => {
  const looked = vi.spyOn(javaText, 'isBlank');
  const options = { initial: null, isBusy: false, onTask: () => {}, onSaved: async () => {} };
  const { result } = renderHook(() => useRegistryForm(options), { wrapper: queryWrapper() });
  let lookedBeforeTheUpdate = 0;
  act(() => {
    // React can run the first updater at once. The second one waits for the next render.
    result.current.typeSecret('TEST-secret-one');
    result.current.typeSecret('TEST-secret-two');
    lookedBeforeTheUpdate = looked.mock.calls.length;
  });
  expect(lookedBeforeTheUpdate).toBe(2);
  expect(result.current.state.isSecretTyped).toBe(true);
});
