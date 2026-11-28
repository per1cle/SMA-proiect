import { DeviceEventEmitter, EmitterSubscription, NativeModules, Platform } from 'react-native';
import { MessageType, Status } from '../model/Models';

export interface FloatingBubbleStatus {
  supported: boolean;
  canDrawOverlays: boolean;
  accessibilityEnabled: boolean;
  bubbleRunning: boolean;
  notificationListenerEnabled: boolean;
  autoScanEnabled: boolean;
}

export interface CapturedScreenEvent {
  packageName: string;
  detectedType: MessageType;
  sender?: string | null;
  subject?: string | null;
  bodyText: string;
  links?: string[];
}

interface NativeFloatingBubbleModule {
  getStatus(): Promise<{
    canDrawOverlays: boolean;
    accessibilityEnabled: boolean;
    bubbleRunning: boolean;
    notificationListenerEnabled?: boolean;
    autoScanEnabled?: boolean;
  }>;
  openOverlayPermissionSettings(): Promise<boolean>;
  openAccessibilitySettings(): Promise<boolean>;
  openNotificationListenerSettings(): Promise<boolean>;
  setAutoScanEnabled(enabled: boolean): Promise<boolean>;
  showAutoScanAlert(
    status: Status,
    title: string,
    subtitle: string,
    advice: string
  ): Promise<boolean>;
  syncTheme(darkMode: boolean): Promise<boolean>;
  showVerdictPopup(
    status: Status,
    title: string,
    subtitle: string,
    advice: string,
    reasons: string[],
    extractedPreview: string | null,
    vibrate: boolean
  ): Promise<boolean>;
  startBubble(): Promise<boolean>;
  stopBubble(): Promise<boolean>;
}

const nativeModule =
  Platform.OS === 'android'
    ? (NativeModules.FloatingBubbleModule as NativeFloatingBubbleModule | undefined)
    : undefined;

const EVENT_SCREEN_CAPTURED = 'SmishBubbleScreenCaptured';
const EVENT_INCOMING_NOTIFICATION = 'SmishIncomingNotification';

export class FloatingBubbleBridge {
  isSupported(): boolean {
    return Platform.OS === 'android' && Boolean(nativeModule);
  }

  async getStatus(): Promise<FloatingBubbleStatus> {
    if (!nativeModule) {
      return {
        supported: false,
        canDrawOverlays: false,
        accessibilityEnabled: false,
        bubbleRunning: false,
        notificationListenerEnabled: false,
        autoScanEnabled: false,
      };
    }
    try {
      const st = await nativeModule.getStatus();
      return {
        supported: true,
        canDrawOverlays: st.canDrawOverlays,
        accessibilityEnabled: st.accessibilityEnabled,
        bubbleRunning: st.bubbleRunning,
        notificationListenerEnabled: Boolean(st.notificationListenerEnabled),
        autoScanEnabled: Boolean(st.autoScanEnabled),
      };
    } catch {
      return {
        supported: false,
        canDrawOverlays: false,
        accessibilityEnabled: false,
        bubbleRunning: false,
        notificationListenerEnabled: false,
        autoScanEnabled: false,
      };
    }
  }

  onScreenCaptured(listener: (event: CapturedScreenEvent) => void): EmitterSubscription | null {
    if (!nativeModule) return null;
    return DeviceEventEmitter.addListener(EVENT_SCREEN_CAPTURED, (raw: CapturedScreenEvent) => {
      listener({
        packageName: raw.packageName || '',
        detectedType: raw.detectedType === 'EMAIL' ? 'EMAIL' : 'SMS',
        sender: raw.sender ?? null,
        subject: raw.subject ?? null,
        bodyText: raw.bodyText || '',
        links: Array.isArray(raw.links) ? raw.links : [],
      });
    });
  }

  onIncomingNotification(listener: (event: CapturedScreenEvent) => void): EmitterSubscription | null {
    if (!nativeModule) return null;
    return DeviceEventEmitter.addListener(EVENT_INCOMING_NOTIFICATION, (raw: CapturedScreenEvent) => {
      listener({
        packageName: raw.packageName || '',
        detectedType: raw.detectedType === 'EMAIL' ? 'EMAIL' : 'SMS',
        sender: raw.sender ?? null,
        subject: raw.subject ?? null,
        bodyText: raw.bodyText || '',
        links: Array.isArray(raw.links) ? raw.links : [],
      });
    });
  }

  async showVerdictPopup(params: {
    status: Status;
    title: string;
    subtitle: string;
    advice: string;
    reasons: string[];
    extractedPreview?: string | null;
    vibrate?: boolean;
  }): Promise<boolean> {
    if (!nativeModule) return false;
    try {
      return await nativeModule.showVerdictPopup(
        params.status,
        params.title,
        params.subtitle,
        params.advice,
        params.reasons,
        params.extractedPreview ?? null,
        params.vibrate ?? true
      );
    } catch {
      return false;
    }
  }

  async showAutoScanAlert(params: {
    status: Status;
    title: string;
    subtitle: string;
    advice: string;
  }): Promise<boolean> {
    if (!nativeModule) return false;
    try {
      return await nativeModule.showAutoScanAlert(
        params.status,
        params.title,
        params.subtitle,
        params.advice
      );
    } catch {
      return false;
    }
  }

  async openOverlayPermissionSettings(): Promise<void> {
    if (!nativeModule) return;
    await nativeModule.openOverlayPermissionSettings();
  }

  async openAccessibilitySettings(): Promise<void> {
    if (!nativeModule) return;
    await nativeModule.openAccessibilitySettings();
  }

  async openNotificationListenerSettings(): Promise<void> {
    if (!nativeModule) return;
    await nativeModule.openNotificationListenerSettings();
  }

  async setAutoScanEnabled(enabled: boolean): Promise<boolean> {
    if (!nativeModule) return false;
    try {
      return await nativeModule.setAutoScanEnabled(enabled);
    } catch {
      return false;
    }
  }

  async syncTheme(darkMode: boolean): Promise<void> {
    if (!nativeModule) return;
    try {
      await nativeModule.syncTheme(darkMode);
    } catch {
      // Ignora cand ruleaza in Expo Go
    }
  }

  async startBubble(): Promise<boolean> {
    if (!nativeModule) return false;
    try {
      return await nativeModule.startBubble();
    } catch {
      return false;
    }
  }

  async stopBubble(): Promise<boolean> {
    if (!nativeModule) return false;
    try {
      return await nativeModule.stopBubble();
    } catch {
      return false;
    }
  }
}

export const floatingBubbleBridge = new FloatingBubbleBridge();
