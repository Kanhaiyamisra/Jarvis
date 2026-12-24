import React, {useEffect, useState} from 'react';
import {Modal, Platform, StyleSheet, View} from 'react-native';
import AsyncStorage from '@react-native-async-storage/async-storage';
import {Button, Surface, Text} from 'react-native-paper';

import {useTheme} from '../../hooks';
import {jarvisAssistant} from './JarvisNative';

const PROMPT_DISMISSED_KEY = 'jarvis_default_assistant_prompt_v2';

/**
 * Chrome-style first-launch prompt asking the user if they want to set Jarvis
 * as their default Android digital assistant (`ROLE_ASSISTANT`).
 *
 * Uses Android's native `RoleManager` dialog with fallback to Voice Input Settings.
 * Intentionally contains zero Sherpa-ONNX wake-word / KWS code.
 */
export const DefaultAssistantPrompt: React.FC<{enabled: boolean}> = ({
  enabled,
}) => {
  const theme = useTheme();
  const [visible, setVisible] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!enabled || Platform.OS !== 'android' || !jarvisAssistant) {
      return;
    }
    let cancelled = false;
    (async () => {
      try {
        const dismissed = await AsyncStorage.getItem(PROMPT_DISMISSED_KEY);
        if (dismissed === '1') {
          return;
        }
        const alreadyDefault = await jarvisAssistant.isDefaultAssistant();
        if (alreadyDefault || cancelled) {
          return;
        }
        // Slight delay so main drawer settles before showing the prompt.
        setTimeout(() => {
          if (!cancelled) {
            setVisible(true);
          }
        }, 700);
      } catch {
        // Ignore non-critical check failures
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [enabled]);

  const dismiss = async () => {
    setVisible(false);
    try {
      await AsyncStorage.setItem(PROMPT_DISMISSED_KEY, '1');
    } catch {
      // ignore
    }
  };

  const accept = async () => {
    if (!jarvisAssistant) {
      await dismiss();
      return;
    }
    setBusy(true);
    try {
      await jarvisAssistant.requestDefaultAssistant();
      await AsyncStorage.setItem(PROMPT_DISMISSED_KEY, '1');
    } catch {
      // ignore
    } finally {
      setBusy(false);
      setVisible(false);
    }
  };

  if (!visible) {
    return null;
  }

  return (
    <Modal
      visible={visible}
      transparent
      animationType="fade"
      onRequestClose={dismiss}>
      <View style={styles.backdrop}>
        <Surface
          elevation={5}
          style={[
            styles.card,
            {
              backgroundColor: theme.colors.surface,
              borderColor: theme.colors.outlineVariant,
            },
          ]}>
          <View
            style={[
              styles.badge,
              {backgroundColor: theme.colors.primaryContainer},
            ]}>
            <Text
              variant="labelSmall"
              style={{color: theme.colors.onPrimaryContainer, fontWeight: '700'}}>
              JARVIS ASSISTANT
            </Text>
          </View>
          <Text
            variant="titleLarge"
            style={[styles.title, {color: theme.colors.onSurface}]}>
            Set Jarvis as your default assistant?
          </Text>
          <Text
            variant="bodyMedium"
            style={[styles.body, {color: theme.colors.onSurfaceVariant}]}>
            Trigger Jarvis anytime with your phone&apos;s assistant gesture or
            power button. Runs offline with Android&apos;s built-in speech
            recognizer — no background model or extra RAM needed.
          </Text>
          <View style={styles.actions}>
            <Button
              mode="text"
              disabled={busy}
              onPress={dismiss}
              style={styles.button}>
              Ask later
            </Button>
            <Button
              mode="contained"
              loading={busy}
              disabled={busy}
              onPress={accept}
              style={styles.button}>
              Set as default
            </Button>
          </View>
        </Surface>
      </View>
    </Modal>
  );
};

const styles = StyleSheet.create({
  backdrop: {
    flex: 1,
    backgroundColor: 'rgba(0,0,0,0.58)',
    justifyContent: 'center',
    alignItems: 'center',
    padding: 24,
  },
  card: {
    width: '100%',
    maxWidth: 400,
    borderRadius: 24,
    borderWidth: 1,
    padding: 22,
  },
  badge: {
    alignSelf: 'flex-start',
    borderRadius: 999,
    paddingHorizontal: 10,
    paddingVertical: 4,
    marginBottom: 12,
  },
  title: {
    fontWeight: '700',
    marginBottom: 8,
  },
  body: {
    lineHeight: 20,
    marginBottom: 20,
  },
  actions: {
    flexDirection: 'row',
    justifyContent: 'flex-end',
    gap: 8,
  },
  button: {
    borderRadius: 12,
  },
});
