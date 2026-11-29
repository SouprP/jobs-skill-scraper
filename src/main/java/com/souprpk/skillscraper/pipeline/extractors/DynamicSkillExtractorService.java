package com.souprpk.skillscraper.pipeline.extractors;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@Primary
@RequiredArgsConstructor
public class DynamicSkillExtractorService implements ISkillExtractor{

    private final AiSkillExtractor aiExtractor;
    private final RegexSkillExtractor regexExtractor;

    // default mode should be regex
    private final AtomicReference<ExtractorMode> currentMode = new AtomicReference<>(ExtractorMode.REGEX);

    @Override
    public Set<String> extractSkills(String jobTitle, String jobDescription) {
        if(currentMode.get() == ExtractorMode.AI){
            try{
                return aiExtractor.extractSkills(jobTitle, jobDescription);
            }catch (Exception ex){
                // AI model either timed out or there is an error of some kind
                log.warn("AI model unreachable {{}}, falling back to regex", ex.getMessage());
                return regexExtractor.extractSkills(jobTitle, jobDescription);
            }

        }

        // if mode is regex
        return regexExtractor.extractSkills(jobTitle, jobDescription);
    }

    public ExtractorMode getCurrentMode(){
        return currentMode.get();
    }

    public void setCurrentMode(ExtractorMode mode){
        currentMode.set(mode);
    }
}
