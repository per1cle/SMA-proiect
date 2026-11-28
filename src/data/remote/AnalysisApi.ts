import { AnalysisRequest, AnalysisResponse } from './dto/AnalysisDto';
import { MockAnalysisApi } from './MockAnalysisApi';

export interface AnalysisApi {
  analyze(request: AnalysisRequest): Promise<AnalysisResponse>;
}

export class RealAnalysisApi implements AnalysisApi {
  private readonly offlineFallback = new MockAnalysisApi();

  constructor(private readonly baseUrl: string) {}

  async analyze(request: AnalysisRequest): Promise<AnalysisResponse> {
    try {
      const response = await fetch(`${this.baseUrl.replace(/\/$/, '')}/v1/analyze`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
        },
        body: JSON.stringify(request),
      });

      if (!response.ok) {
        const error = new Error(response.statusText || 'HTTP Error') as Error & { status?: number };
        error.status = response.status;
        throw error;
      }

      return (await response.json()) as AnalysisResponse;
    } catch (err: unknown) {
      const status = (err as { status?: number })?.status;
      // Daca este eroare HTTP valida de client (ex: 400 / 413 / 429), o propagam;
      // daca este lipsa conexiune internet / server oprit (Network Error), rulam analiza locala Offline
      if (typeof status === 'number' && status >= 400 && status < 500) {
        throw err;
      }
      const localResult = await this.offlineFallback.analyze(request);
      return {
        ...localResult,
        model_version: 'offline-local-1',
      };
    }
  }
}
