import { AppState } from 'react-native';
import { Status } from '../../domain/model/Models';
import { AnalysisApi } from './AnalysisApi';
import { AnalysisRequest, AnalysisResponse, ReasonDto } from './dto/AnalysisDto';

const URGENCY_KEYWORDS = ['urgent', 'imediat', 'blocat', 'suspendat', 'expira', '24 de ore', '24 ore', 'restrict'];
const SENSITIVE_KEYWORDS = ['parola', 'card', 'cod', 'iban', 'pin', 'cvv', 'actualizeaza datele', 'verifica identitatea', 'login'];
const PRIZE_KEYWORDS = ['castigat', 'premiu', 'cadou', 'voucher', 'loterie'];

const KNOWN_BRANDS: Array<{ brand: string; officialDomains: string[] }> = [
  { brand: 'banca transilvania', officialDomains: ['bancatransilvania.ro', 'btrl.ro'] },
  { brand: 'bt', officialDomains: ['bancatransilvania.ro', 'btrl.ro'] },
  { brand: 'ing', officialDomains: ['ing.ro', 'ing.com'] },
  { brand: 'bcr', officialDomains: ['bcr.ro'] },
  { brand: 'raiffeisen', officialDomains: ['raiffeisen.ro'] },
  { brand: 'brd', officialDomains: ['brd.ro'] },
  { brand: 'anaf', officialDomains: ['anaf.ro'] },
  { brand: 'fan courier', officialDomains: ['fancourier.ro'] },
  { brand: 'sameday', officialDomains: ['sameday.ro'] },
  { brand: 'emag', officialDomains: ['emag.ro'] },
  { brand: 'paypal', officialDomains: ['paypal.com'] },
  { brand: 'google', officialDomains: ['google.com', 'gmail.com'] },
];

const FREE_OR_SUSPICIOUS_DOMAINS = [
  'xyz', 'top', 'ru', 'cn', 'tk', 'ml', 'ga', 'cf', 'gq', 'buzz', 'click', 'link',
];

function extractDomain(urlOrEmail: string): string | null {
  const emailMatch = /@([a-zA-Z0-9.-]+\.[a-zA-Z]{2,})/.exec(urlOrEmail);
  if (emailMatch) {
    return emailMatch[1].toLowerCase();
  }
  const urlMatch = /(?:https?:\/\/)?(?:www\.)?([a-zA-Z0-9.-]+\.[a-zA-Z]{2,})/.exec(urlOrEmail);
  return urlMatch ? urlMatch[1].toLowerCase() : null;
}

/** Implementare locala a contractului; include si reguli de Email Phishing (linkuri HTML ascunse, sender spoofing, subiect). */
export class MockAnalysisApi implements AnalysisApi {
  async analyze(request: AnalysisRequest): Promise<AnalysisResponse> {
    if (request.source !== 'OVERLAY' && AppState.currentState === 'active') {
      await new Promise((resolve) => setTimeout(resolve, 400));
    }

    const fullText = [request.subject, request.text].filter(Boolean).join('\n');
    const lower = fullText.toLowerCase();
    const reasons: ReasonDto[] = [];

    // 1. Verificare link-uri HTML ascunse / deghizate ("TEXT_AFISAT -> URL_REAL" sau <a href="...">)
    const allLinks = [...(request.links ?? [])];
    const htmlAnchorRegex = /<a\s+[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)<\/a>/gi;
    let anchorMatch: RegExpExecArray | null;
    while ((anchorMatch = htmlAnchorRegex.exec(request.text)) !== null) {
      const href = anchorMatch[1].trim();
      const label = anchorMatch[2].replace(/<[^>]+>/g, '').trim();
      allLinks.push(label && label !== href ? `${label} -> ${href}` : href);
    }

    let hasHiddenLinkMismatch = false;
    for (const item of allLinks) {
      if (item.includes(' -> ')) {
        const [displayText, realHref] = item.split(' -> ').map((s) => s.trim());
        const displayDomain = extractDomain(displayText);
        const realDomain = extractDomain(realHref);
        if (displayDomain && realDomain && displayDomain !== realDomain) {
          hasHiddenLinkMismatch = true;
          reasons.push({
            code: 'HIDDEN_LINK_MISMATCH',
            message: `Link HTML ascuns: afiseaza "${displayDomain}", dar trimite spre "${realDomain}"`,
          });
        } else if (realDomain) {
          hasHiddenLinkMismatch = true;
          reasons.push({
            code: 'HIDDEN_HTML_LINK',
            message: `Buton/text cu link ascuns catre: ${realDomain}`,
          });
        }
      }
    }

    // 2. Verificare link-uri vizibile in text sau in lista de links
    const linkMatch = /(https?:\/\/\S+|www\.\S+|\b[a-zA-Z0-9-]+\.(ro|com|net|org|xyz|top|ly|ru|tk|info)(\/\S*)?)/i.exec(
      request.text
    );
    if (!hasHiddenLinkMismatch && (linkMatch || allLinks.length > 0)) {
      const sampleUrl = linkMatch ? linkMatch[0] : allLinks[0];
      const domain = extractDomain(sampleUrl) || sampleUrl;
      const tld = domain.split('.').pop()?.toLowerCase() ?? '';
      if (FREE_OR_SUSPICIOUS_DOMAINS.includes(tld) || domain.includes('bit.ly') || domain.includes('tinyurl')) {
        reasons.push({
          code: 'SUSPICIOUS_DOMAIN',
          message: `Link catre un domeniu suspect sau scurtat (${domain})`,
        });
      } else {
        reasons.push({
          code: 'LINK',
          message: `Mesajul contine un link (${domain})`,
          highlight:
            linkMatch && linkMatch.index !== undefined
              ? {
                  start: linkMatch.index,
                  end: linkMatch.index + linkMatch[0].length,
                }
              : null,
        });
      }
    }

    // 3. Verificare Expeditor Email (Sender Spoofing: ex. "Banca Transilvania <alert@scam.xyz>")
    if (request.sender) {
      const senderLower = request.sender.toLowerCase();
      const senderDomain = extractDomain(senderLower);
      if (senderDomain) {
        for (const entry of KNOWN_BRANDS) {
          const mentionsBrandInSenderOrText =
            senderLower.includes(entry.brand) || lower.includes(entry.brand);
          const isOfficial = entry.officialDomains.some(
            (off) => senderDomain === off || senderDomain.endsWith(`.${off}`)
          );
          if (mentionsBrandInSenderOrText && !isOfficial) {
            reasons.push({
              code: 'SENDER_SPOOFING',
              message: `Expeditorul pretinde a fi ${entry.brand.toUpperCase()}, dar trimite de pe domeniul "${senderDomain}"`,
            });
            break;
          }
        }
      }
    }

    // 4. Verificare urgenta (in subiect sau in corpul mesajului)
    if (URGENCY_KEYWORDS.some((kw) => lower.includes(kw))) {
      reasons.push({
        code: 'URGENCY',
        message:
          request.type === 'EMAIL' && request.subject
            ? 'Subiectul sau continutul emailului creeaza o urgenta falsa'
            : 'Mesajul te grabeste sa actionezi',
      });
    }

    // 5. Date personale / financiare
    if (SENSITIVE_KEYWORDS.some((kw) => lower.includes(kw))) {
      reasons.push({
        code: 'SENSITIVE_DATA',
        message: 'Cere date personale, parole sau informatii bancare',
      });
    }

    // 6. Premii / castiguri false
    if (PRIZE_KEYWORDS.some((kw) => lower.includes(kw))) {
      reasons.push({
        code: 'PRIZE',
        message: 'Promite un premiu sau un castig neasteptat',
      });
    }

    // Calcul scor de risc
    const hasCriticalEmailFlag = reasons.some(
      (r) =>
        r.code === 'HIDDEN_LINK_MISMATCH' ||
        r.code === 'SENDER_SPOOFING' ||
        r.code === 'SUSPICIOUS_DOMAIN'
    );
    const baseScore = reasons.length * 0.35 + (hasCriticalEmailFlag ? 0.35 : 0);
    const score = Math.min(1, Number(baseScore.toFixed(2)));

    let status: Status = 'SAFE';
    if (score >= 0.7) {
      status = 'DANGER';
    } else if (score > 0) {
      status = 'SUSPICIOUS';
    }

    let advice =
      request.type === 'EMAIL' ? 'Emailul pare in regula.' : 'Mesajul pare in regula.';
    if (status === 'DANGER') {
      advice =
        request.type === 'EMAIL'
          ? 'PERICOL DE PHISHING! Nu apasa pe linkurile sau butoanele din email si nu raspunde.'
          : 'Nu apasa pe link si nu raspunde. Sterge mesajul.';
    } else if (status === 'SUSPICIOUS') {
      advice =
        request.type === 'EMAIL'
          ? 'Email suspect. Verifica adresa reala a expeditorului si nu introduce date personale.'
          : 'Fii atent. Verifica expeditorul inainte sa faci ceva.';
    }

    return {
      status,
      risk_score: score,
      reasons,
      advice,
      model_version: 'mock-email-v2',
    };
  }
}
