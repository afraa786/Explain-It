import { ReactNode } from 'react';

interface SectionProps {
  title: string;
  children: ReactNode;
}

export default function Section({ title, children }: SectionProps) {
  return (
    <div className="mb-8">
      <h2 className="text-xl font-semibold text-[#f5eef0] mb-4">{title}</h2>
      <div className="bg-graphite border border-[#41292c] rounded-lg p-6">
        {children}
      </div>
    </div>
  );
}
