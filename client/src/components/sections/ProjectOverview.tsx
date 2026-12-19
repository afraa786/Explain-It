import Section from './Section';

interface ProjectOverviewProps {
  projectType: string;
  languages: string[];
  frameworks: string[];
}

export default function ProjectOverview({
  projectType,
  languages,
  frameworks,
}: ProjectOverviewProps) {
  return (
    <Section title="Project Overview">
      <div className="space-y-4">
        <div>
          <span className="text-[#bdadb2] text-sm">Project Type:</span>
          <p className="text-[#f5eef0] font-mono">{projectType}</p>
        </div>
        <div>
          <span className="text-[#bdadb2] text-sm">Languages:</span>
          <p className="text-[#f5eef0] font-mono">{languages.join(', ')}</p>
        </div>
        <div>
          <span className="text-[#bdadb2] text-sm">Frameworks:</span>
          <p className="text-[#f5eef0] font-mono">{frameworks.join(', ')}</p>
        </div>
      </div>
    </Section>
  );
}
