import React from 'react';
import type { ThumbKind } from './showcaseCaseMeta';

export interface CaseThumbSvgProps {
  kind: ThumbKind;
  variant?: 'gallery' | 'compact';
}

const GalleryThumbSvg: React.FC<{ kind: ThumbKind }> = ({ kind }) => {
  switch (kind) {
    case 'orthogonal':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="64" y="7" width="88" height="72" rx="4" fill="rgba(16,185,129,0.06)" stroke="rgba(16,185,129,0.55)" strokeWidth="1.2" />
          <rect x="68" y="11" width="48" height="27" rx="2" fill="rgba(99,102,241,0.22)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="118" y="11" width="30" height="40" rx="2" fill="rgba(59,130,246,0.22)" stroke="#3b82f6" strokeWidth="1.2" />
          <rect x="100" y="53" width="48" height="22" rx="2" fill="rgba(16,185,129,0.22)" stroke="#10b981" strokeWidth="1.2" />
          <rect x="68" y="40" width="30" height="35" rx="2" fill="rgba(245,158,11,0.22)" stroke="#d97706" strokeWidth="1.2" />
          <rect x="100" y="40" width="16" height="11" rx="1.5" fill="rgba(236,72,153,0.24)" stroke="#ec4899" strokeWidth="1.2" />
        </svg>
      );
    case 'perf-speed':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="19" y="14" width="38" height="26" rx="2" fill="rgba(16,185,129,0.22)" stroke="#10b981" strokeWidth="1.1" />
          <rect x="60" y="14" width="28" height="26" rx="2" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.1" />
          <rect x="91" y="14" width="44" height="16" rx="2" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.1" />
          <rect x="91" y="33" width="44" height="17" rx="2" fill="rgba(245,158,11,0.2)" stroke="#d97706" strokeWidth="1.1" />
          <rect x="138" y="14" width="29" height="36" rx="2" fill="rgba(16,185,129,0.22)" stroke="#10b981" strokeWidth="1.1" />
          <rect x="170" y="14" width="27" height="36" rx="2" fill="rgba(139,92,246,0.2)" stroke="#8b5cf6" strokeWidth="1.1" />
          <rect x="19" y="43" width="69" height="29" rx="2" fill="rgba(99,102,241,0.18)" stroke="#6366f1" strokeWidth="1.1" />
          <rect x="91" y="53" width="52" height="19" rx="2" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.1" />
          <rect x="146" y="53" width="51" height="19" rx="2" fill="rgba(16,185,129,0.22)" stroke="#10b981" strokeWidth="1.1" />
        </svg>
      );
    case 'crosscut':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="19" y="14" width="178" height="17" rx="2.5" fill="rgba(99,102,241,0.18)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="19" y="34" width="178" height="17" rx="2.5" fill="rgba(59,130,246,0.18)" stroke="#3b82f6" strokeWidth="1.2" />
          <rect x="19" y="54" width="178" height="18" rx="2.5" fill="rgba(16,185,129,0.16)" stroke="#10b981" strokeWidth="1.2" />
          <line x1="10" y1="32.5" x2="206" y2="32.5" stroke="#4f46e5" strokeWidth="1.2" strokeDasharray="4 2.5" />
          <line x1="10" y1="52.5" x2="206" y2="52.5" stroke="#4f46e5" strokeWidth="1.2" strokeDasharray="4 2.5" />
        </svg>
      );
    case 'defect':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="19" y="14" width="178" height="14" rx="2" fill="rgba(245,158,11,0.18)" stroke="#d97706" strokeWidth="1.2" />
          <rect x="21" y="33" width="32" height="22" rx="2.5" fill="rgba(225,29,72,0.12)" stroke="#e11d48" strokeWidth="1.2" strokeDasharray="3 2" />
          <circle cx="37" cy="44" r="4" fill="#e11d48" />
          <rect x="58" y="32" width="139" height="40" rx="2.5" fill="rgba(16,185,129,0.18)" stroke="#10b981" strokeWidth="1.2" />
          <rect x="19" y="59" width="35" height="13" rx="2" fill="rgba(139,92,246,0.18)" stroke="#8b5cf6" strokeWidth="1.2" />
        </svg>
      );
    case 'remnant':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="24" y="9" width="168" height="68" rx="4" fill="rgba(245,158,11,0.07)" stroke="rgba(217,119,6,0.5)" strokeWidth="1.2" strokeDasharray="4 2.5" />
          <rect x="29" y="14" width="84" height="39" rx="2.5" fill="rgba(59,130,246,0.18)" stroke="#3b82f6" strokeWidth="1.2" />
          <rect x="117" y="14" width="70" height="18" rx="2" fill="rgba(16,185,129,0.18)" stroke="#10b981" strokeWidth="1.2" />
          <rect x="117" y="35" width="70" height="18" rx="2" fill="rgba(99,102,241,0.18)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="29" y="57" width="158" height="15" rx="2" fill="rgba(245,158,11,0.2)" stroke="#d97706" strokeWidth="1.2" />
        </svg>
      );
    case 'contour':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <polygon points="21,14 78,14 78,34 45,34 45,72 21,72" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.2" strokeLinejoin="round" />
          <polygon points="50,39 102,39 92,72 50,72" fill="rgba(16,185,129,0.2)" stroke="#10b981" strokeWidth="1.2" strokeLinejoin="round" />
          <polygon points="83,14 148,14 148,72 110,72 110,36 83,36" fill="rgba(245,158,11,0.2)" stroke="#d97706" strokeWidth="1.2" strokeLinejoin="round" />
          <polygon points="154,14 196,14 196,52 164,72 154,72" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.2" strokeLinejoin="round" />
        </svg>
      );
    case 'marker':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <polygon points="20,14 66,14 73,41 20,41" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.2" strokeLinejoin="round" />
          <polygon points="20,45 73,45 66,72 20,72" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.2" strokeLinejoin="round" />
          <polygon points="78,14 128,18 128,42 78,42" fill="rgba(16,185,129,0.2)" stroke="#10b981" strokeWidth="1.2" strokeLinejoin="round" />
          <polygon points="78,46 126,46 132,72 78,72" fill="rgba(245,158,11,0.2)" stroke="#d97706" strokeWidth="1.2" strokeLinejoin="round" />
          <rect x="134" y="14" width="24" height="58" rx="2.5" fill="rgba(139,92,246,0.18)" stroke="#8b5cf6" strokeWidth="1.2" />
          <line x1="165" y1="6" x2="165" y2="80" stroke="#10b981" strokeWidth="1.6" strokeDasharray="3.5 2" />
          <path d="m178 43-10 0m4-4-4 4 4 4" fill="none" stroke="#10b981" strokeWidth="1.4" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case 'slitting':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="20" y="13" width="46" height="60" rx="2" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="70" y="13" width="52" height="60" rx="2" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.2" />
          <rect x="126" y="13" width="38" height="60" rx="2" fill="rgba(16,185,129,0.2)" stroke="#10b981" strokeWidth="1.2" />
          <rect x="168" y="13" width="20" height="60" rx="2" fill="rgba(245,158,11,0.22)" stroke="#d97706" strokeWidth="1.2" />
          <rect x="191" y="13" width="6" height="60" rx="1" fill="rgba(225,29,72,0.14)" stroke="#e11d48" strokeWidth="1" strokeDasharray="2 1.5" />
        </svg>
      );
    case 'grain-lock':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="20" y="14" width="84" height="26" rx="2.5" fill="rgba(245,158,11,0.2)" stroke="#d97706" strokeWidth="1.2" />
          <rect x="110" y="14" width="86" height="26" rx="2.5" fill="rgba(245,158,11,0.2)" stroke="#d97706" strokeWidth="1.2" />
          <path d="M34 27h56m-7-4 7 4-7 4M124 27h56m-7-4 7 4-7 4" fill="none" stroke="#b45309" strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" />
          <rect x="20" y="45" width="118" height="27" rx="2.5" fill="rgba(99,102,241,0.18)" stroke="#6366f1" strokeWidth="1.2" />
          <path d="M40 58.5h78m-7-4 7 4-7 4" fill="none" stroke="#4f46e5" strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case 'grain-free':
    case 'rotate-ok':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="20" y="14" width="54" height="58" rx="2.5" fill="rgba(16,185,129,0.2)" stroke="#10b981" strokeWidth="1.2" />
          <rect x="80" y="14" width="56" height="27" rx="2.5" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="80" y="45" width="56" height="27" rx="2.5" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.2" />
          <rect x="142" y="14" width="54" height="58" rx="2.5" fill="rgba(16,185,129,0.16)" stroke="#10b981" strokeWidth="1.2" />
          <path d="M161 36a9 9 0 1 1-4 10m0-5v5h5" fill="none" stroke="#059669" strokeWidth="1.4" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case 'block':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="18" y="9" width="128" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="30" y="21" width="166" height="44" rx="3" fill="rgba(225,29,72,0.12)" stroke="#e11d48" strokeWidth="1.4" strokeDasharray="4.5 2.5" />
          <path d="M168 35l14 16m0-16-14 16" fill="none" stroke="#e11d48" strokeWidth="1.8" strokeLinecap="round" />
        </svg>
      );
    case 'gap':
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="22" y="15" width="72" height="56" rx="3" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="122" y="15" width="72" height="56" rx="3" fill="rgba(16,185,129,0.2)" stroke="#10b981" strokeWidth="1.2" />
          <line x1="108" y1="13" x2="108" y2="73" stroke="#d97706" strokeWidth="1.3" strokeDasharray="3 2" />
          <path d="M97 43h22m-18-3-4 3 4 3m14-6 4 3-4 3" fill="none" stroke="#d97706" strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    default:
      return (
        <svg viewBox="0 0 216 86" className="mp-case-thumb-gallery" aria-hidden="true">
          <rect x="14" y="9" width="188" height="68" rx="4" fill="rgba(148,163,184,0.08)" stroke="rgba(100,116,139,0.45)" strokeWidth="1.2" />
          <rect x="20" y="14" width="96" height="34" rx="2.5" fill="rgba(99,102,241,0.2)" stroke="#6366f1" strokeWidth="1.2" />
          <rect x="120" y="14" width="76" height="34" rx="2.5" fill="rgba(16,185,129,0.2)" stroke="#10b981" strokeWidth="1.2" />
          <rect x="20" y="52" width="176" height="20" rx="2.5" fill="rgba(59,130,246,0.2)" stroke="#3b82f6" strokeWidth="1.2" />
        </svg>
      );
  }
};

/** Minimalist SVG geometry thumbnail that visually explains each case's cutting pattern at a glance. */
export const CaseThumbSvg: React.FC<CaseThumbSvgProps> = ({ kind, variant = 'compact' }) => {
  if (variant === 'gallery') {
    return <GalleryThumbSvg kind={kind} />;
  }

  switch (kind) {
    case 'orthogonal':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="8" y="2" width="36" height="32" rx="3" fill="#ecfdf5" stroke="#10b981" />
          <rect x="10" y="4" width="19" height="11" rx="1" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="30" y="4" width="12" height="17" rx="1" fill="#dbeafe" stroke="#3b82f6" />
          <rect x="23" y="22" width="19" height="10" rx="1" fill="#d1fae5" stroke="#10b981" />
          <rect x="10" y="16" width="12" height="16" rx="1" fill="#fef3c7" stroke="#d97706" />
          <rect x="23" y="16" width="6" height="5" rx="1" fill="#fce7f3" stroke="#ec4899" />
        </svg>
      );
    case 'perf-speed':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="4" y="4" width="14" height="12" rx="1" fill="#d1fae5" stroke="#10b981" />
          <rect x="20" y="4" width="12" height="12" rx="1" fill="#dbeafe" stroke="#3b82f6" />
          <rect x="34" y="4" width="14" height="12" rx="1" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="4" y="18" width="20" height="14" rx="1" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="26" y="18" width="22" height="14" rx="1" fill="#d1fae5" stroke="#10b981" />
        </svg>
      );
    case 'crosscut':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="4" y="4" width="44" height="9" rx="1.5" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="4" y="15" width="44" height="9" rx="1.5" fill="#dbeafe" stroke="#3b82f6" />
          <line x1="2" y1="14" x2="50" y2="14" stroke="#4f46e5" strokeDasharray="2 1.5" />
          <line x1="2" y1="25" x2="50" y2="25" stroke="#4f46e5" strokeDasharray="2 1.5" />
        </svg>
      );
    case 'defect':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="4" y="4" width="44" height="7" rx="1.5" fill="#fef3c7" stroke="#d97706" />
          <rect x="6" y="14" width="7" height="7" rx="1" fill="#fee2e2" stroke="#e11d48" />
          <rect x="16" y="13" width="32" height="19" rx="1.5" fill="#d1fae5" stroke="#10b981" />
          <rect x="4" y="23" width="10" height="9" rx="1.5" fill="#ede9fe" stroke="#8b5cf6" />
        </svg>
      );
    case 'remnant':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="4" y="4" width="26" height="19" rx="1.5" fill="#dbeafe" stroke="#3b82f6" />
          <rect x="32" y="4" width="16" height="9" rx="1.5" fill="#d1fae5" stroke="#10b981" />
          <rect x="32" y="15" width="16" height="8" rx="1.5" fill="#d1fae5" stroke="#10b981" />
          <rect x="4" y="25" width="44" height="7" rx="1.5" fill="#fef3c7" stroke="#d97706" />
        </svg>
      );
    case 'contour':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <polygon points="5,5 25,5 25,14 14,14 14,30 5,30" fill="#e0e7ff" stroke="#6366f1" />
          <polygon points="16,16 34,16 30,31 16,31" fill="#d1fae5" stroke="#10b981" />
          <polygon points="27,5 47,5 47,29 36,29 36,14 27,14" fill="#fef3c7" stroke="#d97706" />
        </svg>
      );
    case 'marker':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <polygon points="5,5 21,5 23,16 5,16" fill="#e0e7ff" stroke="#6366f1" />
          <polygon points="5,19 23,19 21,31 5,31" fill="#dbeafe" stroke="#3b82f6" />
          <polygon points="25,5 39,7 39,17 25,17" fill="#d1fae5" stroke="#10b981" />
          <rect x="25" y="20" width="13" height="11" rx="1.5" fill="#fef3c7" stroke="#d97706" />
          <line x1="41" y1="3" x2="41" y2="33" stroke="#10b981" strokeWidth="1.5" strokeDasharray="2 1.5" />
        </svg>
      );
    case 'slitting':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="5" y="4" width="13" height="28" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="19" y="4" width="13" height="28" fill="#dbeafe" stroke="#3b82f6" />
          <rect x="33" y="4" width="9" height="28" fill="#d1fae5" stroke="#10b981" />
          <rect x="43" y="4" width="5" height="28" fill="#fef3c7" stroke="#d97706" />
        </svg>
      );
    case 'grain-lock':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="5" y="5" width="20" height="12" rx="1.5" fill="#fef3c7" stroke="#d97706" />
          <rect x="27" y="5" width="20" height="12" rx="1.5" fill="#fef3c7" stroke="#d97706" />
          <line x1="8" y1="11" x2="22" y2="11" stroke="#b45309" strokeWidth="1.2" />
          <line x1="30" y1="11" x2="44" y2="11" stroke="#b45309" strokeWidth="1.2" />
          <rect x="5" y="19" width="26" height="11" rx="1.5" fill="#e0e7ff" stroke="#6366f1" />
        </svg>
      );
    case 'grain-free':
    case 'rotate-ok':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="5" y="5" width="22" height="26" rx="1.5" fill="#d1fae5" stroke="#10b981" />
          <rect x="29" y="5" width="18" height="12" rx="1.5" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="29" y="19" width="18" height="12" rx="1.5" fill="#dbeafe" stroke="#3b82f6" />
        </svg>
      );
    case 'block':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="34" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="6" y="8" width="42" height="18" rx="2" fill="rgba(225,29,72,0.12)" stroke="#e11d48" strokeDasharray="2.5 1.5" />
        </svg>
      );
    case 'gap':
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="6" y="6" width="17" height="24" rx="2" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="29" y="6" width="17" height="24" rx="2" fill="#d1fae5" stroke="#10b981" />
          <line x1="26" y1="6" x2="26" y2="30" stroke="#d97706" strokeDasharray="2 1.5" />
        </svg>
      );
    default:
      return (
        <svg viewBox="0 0 52 36" className="mp-case-thumb" aria-hidden="true">
          <rect x="2" y="2" width="48" height="32" rx="3" fill="#f4f5f8" stroke="#d4d8e1" />
          <rect x="5" y="5" width="24" height="15" rx="1.5" fill="#e0e7ff" stroke="#6366f1" />
          <rect x="31" y="5" width="16" height="15" rx="1.5" fill="#d1fae5" stroke="#10b981" />
          <rect x="5" y="22" width="42" height="9" rx="1.5" fill="#dbeafe" stroke="#3b82f6" />
        </svg>
      );
  }
};
