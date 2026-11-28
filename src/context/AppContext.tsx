import React, { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { AppState } from 'react-native';
import {
  analyzeAndSaveUseCase,
  hapticsService,
  historyRepository,
  settingsRepository,
} from '../di/AppContainer';
import { AnalysisInput, ScanEntry, Status } from '../domain/model/Models';
import {
  floatingBubbleBridge,
  FloatingBubbleStatus,
} from '../domain/overlay/FloatingBubbleBridge';
import { getPalette, statusLabel, ThemePalette } from '../ui/theme/Theme';

export type AnalysisUiState =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'success'; entry: ScanEntry }
  | { status: 'error'; message: string };

interface AppContextValue {
  // Theme state
  darkMode: boolean;
  setDarkMode: (dark: boolean) => Promise<void>;
  toggleDarkMode: () => Promise<void>;
  palette: ThemePalette;

  // Analysis state (echivalent AnalysisViewModel)
  analysisState: AnalysisUiState;
  vibrationEnabled: boolean;
  setVibrationEnabled: (enabled: boolean) => Promise<void>;
  analyze: (input: AnalysisInput, saveText?: boolean) => Promise<void>;
  resetAnalysis: () => void;

  // Floating Bubble & Background Auto-Scan state (Android)
  bubbleStatus: FloatingBubbleStatus;
  refreshBubbleStatus: () => Promise<void>;
  toggleFloatingBubble: (enable: boolean) => Promise<void>;
  toggleAutoScan: (enable: boolean) => Promise<void>;
  openOverlayPermission: () => Promise<void>;
  openAccessibilityPermission: () => Promise<void>;
  openNotificationListenerPermission: () => Promise<void>;

  // History state (echivalent HistoryViewModel)
  entries: ScanEntry[];
  statusFilter: Status | null;
  setStatusFilter: (status: Status | null) => void;
  query: string;
  setQuery: (q: string) => void;
  refreshHistory: () => Promise<void>;
  getEntryById: (id: number) => Promise<ScanEntry | null>;
  setNote: (entry: ScanEntry, note: string) => Promise<ScanEntry>;
  toggleReported: (entry: ScanEntry) => Promise<ScanEntry>;
  toggleFalsePositive: (entry: ScanEntry) => Promise<ScanEntry>;
  deleteEntry: (id: number) => Promise<void>;
  clearHistory: () => Promise<void>;
}

const AppContext = createContext<AppContextValue | undefined>(undefined);

export const AppProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [darkMode, setDarkModeState] = useState<boolean>(false);
  const [analysisState, setAnalysisState] = useState<AnalysisUiState>({ status: 'idle' });
  const [vibrationEnabled, setVibrationState] = useState<boolean>(true);

  const [entries, setEntries] = useState<ScanEntry[]>([]);
  const [statusFilter, setStatusFilter] = useState<Status | null>(null);
  const [query, setQuery] = useState<string>('');
  const [bubbleStatus, setBubbleStatus] = useState<FloatingBubbleStatus>({
    supported: floatingBubbleBridge.isSupported(),
    canDrawOverlays: false,
    accessibilityEnabled: false,
    bubbleRunning: false,
    notificationListenerEnabled: false,
    autoScanEnabled: false,
  });

  const refreshBubbleStatus = useCallback(async () => {
    const st = await floatingBubbleBridge.getStatus();
    setBubbleStatus(st);
  }, []);

  useEffect(() => {
    settingsRepository.getVibrationEnabled().then(setVibrationState);
    settingsRepository.getDarkMode().then(setDarkModeState);
    settingsRepository.getAutoScanEnabled().then(async (savedAuto) => {
      const st = await floatingBubbleBridge.getStatus();
      if (savedAuto && st.notificationListenerEnabled) {
        await floatingBubbleBridge.setAutoScanEnabled(true);
      }
      await refreshBubbleStatus();
    });
  }, [refreshBubbleStatus]);

  useEffect(() => {
    void floatingBubbleBridge.syncTheme(darkMode);
  }, [darkMode]);

  const setDarkMode = useCallback(async (dark: boolean) => {
    setDarkModeState(dark);
    await settingsRepository.setDarkMode(dark);
  }, []);

  const toggleDarkMode = useCallback(async () => {
    setDarkModeState((prev) => {
      const next = !prev;
      settingsRepository.setDarkMode(next);
      return next;
    });
  }, []);

  const palette = getPalette(darkMode);

  const refreshHistory = useCallback(async () => {
    try {
      const list = await historyRepository.search(statusFilter, query);
      setEntries(list);
    } catch {
      setEntries([]);
    }
  }, [statusFilter, query]);

  useEffect(() => {
    refreshHistory();
  }, [refreshHistory]);

  // Cand utilizatorul revine in aplicatie, reimprospatam statusul permisiunilor si istoricul
  useEffect(() => {
    const sub = AppState.addEventListener('change', (nextAppState) => {
      if (nextAppState === 'active') {
        void refreshBubbleStatus();
        void refreshHistory();
      }
    });
    return () => sub.remove();
  }, [refreshBubbleStatus, refreshHistory]);

  // Asculta evenimentul cand bula plutitoare este apasata intr-o alta aplicatie (SMS / Gmail)
  useEffect(() => {
    const subscription = floatingBubbleBridge.onScreenCaptured(async (captured) => {
      try {
        const savedEntry = await analyzeAndSaveUseCase.execute(
          {
            text: captured.bodyText,
            type: captured.detectedType,
            source: 'OVERLAY',
            sender: captured.sender ?? null,
            subject: captured.subject ?? null,
            links: captured.links ?? [],
          },
          true
        );

        const percent = Math.round(savedEntry.result.riskScore * 100);
        const label = statusLabel(savedEntry.result.status);
        const metaParts = [`Tip: ${savedEntry.type}`];
        if (savedEntry.sender) {
          metaParts.push(`Expeditor: ${savedEntry.sender}`);
        }
        if (savedEntry.subject) {
          metaParts.push(`Subiect: ${savedEntry.subject}`);
        }

        // Afisam popup-ul IMEDIAT peste aplicatia curenta (SMS / Gmail)
        await floatingBubbleBridge.showVerdictPopup({
          status: savedEntry.result.status,
          title: `${label}  -  Risc ${percent}%`,
          subtitle: metaParts.join('  |  '),
          advice: savedEntry.result.advice,
          reasons: savedEntry.result.reasons.map((r) => r.message),
          extractedPreview: captured.bodyText.slice(0, 220),
          vibrate: vibrationEnabled,
        });

        if (vibrationEnabled) {
          hapticsService.signal(savedEntry.result.status);
        }

        void refreshHistory();
      } catch (e: unknown) {
        const err = e as { message?: string };
        await floatingBubbleBridge.showVerdictPopup({
          status: 'UNKNOWN',
          title: 'EROARE ANALIZA',
          subtitle: `Tip: ${captured.detectedType}`,
          advice: err.message || 'Nu s-a putut finaliza analiza mesajului de pe ecran.',
          reasons: [],
          extractedPreview: captured.bodyText.slice(0, 180),
          vibrate: false,
        });
      }
    });

    return () => {
      subscription?.remove();
    };
  }, [vibrationEnabled, refreshHistory]);

  // Asculta notificarile de SMS / Email nou sosite in fundal (Analiza Automata)
  useEffect(() => {
    const subscription = floatingBubbleBridge.onIncomingNotification(async (incoming) => {
      try {
        const savedEntry = await analyzeAndSaveUseCase.execute(
          {
            text: incoming.bodyText,
            type: incoming.detectedType,
            source: 'SMS_AUTO',
            sender: incoming.sender ?? null,
            subject: incoming.subject ?? null,
            links: incoming.links ?? [],
          },
          true
        );

        const percent = Math.round(savedEntry.result.riskScore * 100);
        const label = statusLabel(savedEntry.result.status);
        const metaParts = [`Tip: ${savedEntry.type} (Auto)`];
        if (savedEntry.sender) {
          metaParts.push(`Expeditor: ${savedEntry.sender}`);
        }
        if (savedEntry.subject) {
          metaParts.push(`Subiect: ${savedEntry.subject}`);
        }
        const subtitle = metaParts.join('  |  ');
        const title = `${label}  -  Risc ${percent}%`;

        // Trimitem notificare de alerta si vibratie
        await floatingBubbleBridge.showAutoScanAlert({
          status: savedEntry.result.status,
          title,
          subtitle,
          advice: savedEntry.result.advice,
        });

        // Daca bula plutitoare este activa si mesajul e SUSPICIOUS sau DANGER, afisam si popup-ul
        const currentSt = await floatingBubbleBridge.getStatus();
        if (
          currentSt.bubbleRunning &&
          (savedEntry.result.status === 'DANGER' || savedEntry.result.status === 'SUSPICIOUS')
        ) {
          await floatingBubbleBridge.showVerdictPopup({
            status: savedEntry.result.status,
            title,
            subtitle,
            advice: savedEntry.result.advice,
            reasons: savedEntry.result.reasons.map((r) => r.message),
            extractedPreview: incoming.bodyText.slice(0, 220),
            vibrate: vibrationEnabled,
          });
        }

        if (vibrationEnabled) {
          hapticsService.signal(savedEntry.result.status);
        }

        void refreshHistory();
      } catch {
        // Ignora erorile silentioase din fundal
      }
    });

    return () => {
      subscription?.remove();
    };
  }, [vibrationEnabled, refreshHistory]);

  const toggleFloatingBubble = useCallback(
    async (enable: boolean) => {
      if (enable) {
        const current = await floatingBubbleBridge.getStatus();
        if (!current.canDrawOverlays) {
          await floatingBubbleBridge.openOverlayPermissionSettings();
          return;
        }
        await floatingBubbleBridge.startBubble();
      } else {
        await floatingBubbleBridge.stopBubble();
      }
      await refreshBubbleStatus();
    },
    [refreshBubbleStatus]
  );

  const toggleAutoScan = useCallback(
    async (enable: boolean) => {
      if (enable) {
        const current = await floatingBubbleBridge.getStatus();
        if (!current.notificationListenerEnabled) {
          await floatingBubbleBridge.openNotificationListenerSettings();
          return;
        }
        await floatingBubbleBridge.setAutoScanEnabled(true);
        await settingsRepository.setAutoScanEnabled(true);
      } else {
        await floatingBubbleBridge.setAutoScanEnabled(false);
        await settingsRepository.setAutoScanEnabled(false);
      }
      await refreshBubbleStatus();
    },
    [refreshBubbleStatus]
  );

  const openOverlayPermission = useCallback(async () => {
    await floatingBubbleBridge.openOverlayPermissionSettings();
  }, []);

  const openAccessibilityPermission = useCallback(async () => {
    await floatingBubbleBridge.openAccessibilitySettings();
  }, []);

  const openNotificationListenerPermission = useCallback(async () => {
    await floatingBubbleBridge.openNotificationListenerSettings();
  }, []);

  const setVibrationEnabled = useCallback(async (enabled: boolean) => {
    setVibrationState(enabled);
    await settingsRepository.setVibrationEnabled(enabled);
  }, []);

  const analyze = useCallback(
    async (input: AnalysisInput, saveText = true) => {
      setAnalysisState({ status: 'loading' });
      try {
        const savedEntry = await analyzeAndSaveUseCase.execute(input, saveText);
        setAnalysisState({ status: 'success', entry: savedEntry });
        if (vibrationEnabled) {
          hapticsService.signal(savedEntry.result.status);
        }
        await refreshHistory();
      } catch (e: unknown) {
        const err = e as { message?: string };
        setAnalysisState({
          status: 'error',
          message: err.message || 'Eroare necunoscuta',
        });
      }
    },
    [vibrationEnabled, refreshHistory]
  );

  const resetAnalysis = useCallback(() => {
    setAnalysisState({ status: 'idle' });
  }, []);

  const getEntryById = useCallback(async (id: number) => {
    return historyRepository.getById(id);
  }, []);

  const updateEntry = useCallback(
    async (updated: ScanEntry) => {
      await historyRepository.update(updated);
      await refreshHistory();
      return updated;
    },
    [refreshHistory]
  );

  const setNote = useCallback(
    async (entry: ScanEntry, note: string) => updateEntry({ ...entry, note }),
    [updateEntry]
  );

  const toggleReported = useCallback(
    async (entry: ScanEntry) => updateEntry({ ...entry, reported: !entry.reported }),
    [updateEntry]
  );

  const toggleFalsePositive = useCallback(
    async (entry: ScanEntry) => updateEntry({ ...entry, falsePositive: !entry.falsePositive }),
    [updateEntry]
  );

  const deleteEntry = useCallback(
    async (id: number) => {
      await historyRepository.delete(id);
      await refreshHistory();
    },
    [refreshHistory]
  );

  const clearHistory = useCallback(async () => {
    await historyRepository.clear();
    await refreshHistory();
  }, [refreshHistory]);

  return (
    <AppContext.Provider
      value={{
        darkMode,
        setDarkMode,
        toggleDarkMode,
        palette,
        analysisState,
        vibrationEnabled,
        setVibrationEnabled,
        analyze,
        resetAnalysis,
        bubbleStatus,
        refreshBubbleStatus,
        toggleFloatingBubble,
        toggleAutoScan,
        openOverlayPermission,
        openAccessibilityPermission,
        openNotificationListenerPermission,
        entries,
        statusFilter,
        setStatusFilter,
        query,
        setQuery,
        refreshHistory,
        getEntryById,
        setNote,
        toggleReported,
        toggleFalsePositive,
        deleteEntry,
        clearHistory,
      }}
    >
      {children}
    </AppContext.Provider>
  );
};

export function useApp(): AppContextValue {
  const ctx = useContext(AppContext);
  if (!ctx) {
    throw new Error('useApp trebuie folosit in interiorul AppProvider');
  }
  return ctx;
}
